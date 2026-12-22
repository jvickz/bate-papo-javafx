package br.com.wavecove.client;

import com.sun.jna.Callback;
import com.sun.jna.CallbackReference;
import com.sun.jna.Function;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Platform;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.PointerByReference;
import com.sun.jna.win32.StdCallLibrary;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** WASAPI process loopback captures output from other apps, excluding Wave Cove playout. */
final class WindowsScreenAudio implements ScreenAudioCapture.Subscription {
    private static final int PROCESS_LOOPBACK_MIN_BUILD = 20_348;
    private static final int SAMPLE_RATE = 48_000;
    private static final int BYTES_PER_FRAME = 4;
    private static final int WAIT_TIMEOUT = 258;
    private static final int AUDCLNT_BUFFERFLAGS_SILENT = 2;
    private static final int AUDCLNT_STREAMFLAGS_LOOPBACK = 0x00020000;
    private static final int AUDCLNT_STREAMFLAGS_EVENTCALLBACK = 0x00040000;
    private static final int AUDCLNT_STREAMFLAGS_AUTOCONVERTPCM = 0x80000000;

    private final Consumer<byte[]> samples;
    private final Consumer<Throwable> failure;
    private final Thread worker;
    private volatile boolean closed;

    static boolean isSupported() {
        if (!Platform.isWindows()) return false;
        // OSVERSIONINFOW contains five DWORDs and 128 wide characters.
        try (var version = new Memory(5 * Integer.BYTES + 128 * Character.BYTES)) {
            version.clear();
            version.setInt(0, (int) version.size());
            return NtDll.INSTANCE.RtlGetVersion(version) == 0
                    && version.getInt(3 * Integer.BYTES) >= PROCESS_LOOPBACK_MIN_BUILD;
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    static ScreenAudioCapture.Subscription start(Consumer<byte[]> samples, Consumer<Throwable> failure) {
        var capture = new WindowsScreenAudio(samples, failure);
        capture.worker.start();
        return capture;
    }

    private WindowsScreenAudio(Consumer<byte[]> samples, Consumer<Throwable> failure) {
        this.samples = samples;
        this.failure = failure;
        worker = Thread.ofPlatform().daemon().name("wavecove-screen-audio").unstarted(this::run);
    }

    private void run() {
        if (closed) return;
        try {
            if (!Platform.isWindows()) throw new IllegalStateException("Captura de áudio disponível apenas no Windows.");
            check(Ole32.INSTANCE.CoInitializeEx(null, 0), "CoInitializeEx");
            try {
                record();
            } finally {
                Ole32.INSTANCE.CoUninitialize();
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException error) {
            reportFailure(error.getCause());
        } catch (TimeoutException | RuntimeException | LinkageError error) {
            reportFailure(error);
        }
    }

    private void record() throws InterruptedException, ExecutionException, TimeoutException {
        Pointer client = Activation.open();
        Pointer event = null;
        Pointer capture = null;
        boolean started = false;
        try (var format = pcmFormat()) {
            if (closed) return;
            int flags = AUDCLNT_STREAMFLAGS_LOOPBACK | AUDCLNT_STREAMFLAGS_EVENTCALLBACK
                    | AUDCLNT_STREAMFLAGS_AUTOCONVERTPCM;
            check(call(client, 3, 0, flags, 0L, 0L, format, null), "IAudioClient.Initialize");
            var service = new PointerByReference();
            check(call(client, 14, Activation.IID_CAPTURE_CLIENT, service), "IAudioClient.GetService");
            capture = service.getValue();
            event = Kernel32.INSTANCE.CreateEventW(null, false, false, null);
            if (event == null) throw new IllegalStateException("CreateEventW: " + Native.getLastError());
            check(call(client, 13, event), "IAudioClient.SetEventHandle");
            if (closed) return;
            check(call(client, 10), "IAudioClient.Start");
            started = true;
            readPackets(capture, event);
        } finally {
            if (started) call(client, 11);
            release(capture);
            release(client);
            if (event != null) Kernel32.INSTANCE.CloseHandle(event);
        }
    }

    private void readPackets(Pointer capture, Pointer event) {
        var packetFrames = new IntByReference();
        var packetFlags = new IntByReference();
        var data = new PointerByReference();
        var pending = new ArrayList<byte[]>();
        var chunks = new PcmChunks();
        while (!closed) {
            int waited = Kernel32.INSTANCE.WaitForSingleObject(event, 50);
            if (waited == WAIT_TIMEOUT) continue;
            if (waited != 0) throw new IllegalStateException("WaitForSingleObject: " + Native.getLastError());

            while (!closed) {
                check(call(capture, 5, packetFrames), "IAudioCaptureClient.GetNextPacketSize");
                if (packetFrames.getValue() == 0) break;
                check(call(capture, 3, data, packetFrames, packetFlags, null, null), "IAudioCaptureClient.GetBuffer");
                int frames = packetFrames.getValue();
                if (frames == 0) break;
                try {
                    boolean silent = (packetFlags.getValue() & AUDCLNT_BUFFERFLAGS_SILENT) != 0;
                    chunks.append(silent ? null : data.getValue(), frames, pending::add);
                } finally {
                    check(call(capture, 4, frames), "IAudioCaptureClient.ReleaseBuffer");
                }
                pending.forEach(this::deliver);
                pending.clear();
            }
        }
    }

    private synchronized void deliver(byte[] pcm) {
        if (!closed) samples.accept(pcm);
    }

    private synchronized void reportFailure(Throwable error) {
        if (!closed) {
            try { failure.accept(error); }
            catch (RuntimeException | LinkageError ignored) { }
        }
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        worker.interrupt();
    }

    private static Memory pcmFormat() {
        var format = new Memory(18); // WAVEFORMATEX, with no extended format bytes.
        format.clear();
        format.setShort(0, (short) 1); // WAVE_FORMAT_PCM
        format.setShort(2, (short) 2);
        format.setInt(4, SAMPLE_RATE);
        format.setInt(8, SAMPLE_RATE * BYTES_PER_FRAME);
        format.setShort(12, (short) BYTES_PER_FRAME);
        format.setShort(14, (short) 16);
        return format;
    }

    static final class PcmChunks {
        private byte[] chunk = new byte[(SAMPLE_RATE / 100) * BYTES_PER_FRAME];
        private int filled;

        void append(Pointer packet, int frames, Consumer<byte[]> output) {
            int size = frames * BYTES_PER_FRAME;
            for (int offset = 0; offset < size; ) {
                int count = Math.min(size - offset, chunk.length - filled);
                if (packet == null) Arrays.fill(chunk, filled, filled + count, (byte) 0);
                else packet.read(offset, chunk, filled, count);
                filled += count;
                offset += count;
                if (filled == chunk.length) {
                    output.accept(chunk);
                    chunk = new byte[chunk.length];
                    filled = 0;
                }
            }
        }
    }

    private static final class Activation {
        private static final Pointer IID_IUNKNOWN = guid("00000000-0000-0000-c000-000000000046");
        private static final Pointer IID_AGILE_OBJECT = guid("94ea2b94-e9cc-49e0-c0ff-ee64ca8f5b90");
        private static final Pointer IID_COMPLETION_HANDLER = guid("41d949ab-9862-444a-80f6-c261334da5eb");
        private static final Pointer IID_AUDIO_CLIENT = guid("1cb9ad4c-dbfa-4c32-b178-c2f568a703b2");
        private static final Pointer IID_CAPTURE_CLIENT = guid("c8adbd64-e71e-48a0-a4de-185c395cd317");
        private static final int E_NOINTERFACE = 0x80004002;
        private static final int E_FAIL = 0x80004005;

        // Keep JNA callbacks alive for as long as Windows retains a COM reference, even after a timeout.
        private static final ConcurrentHashMap<Long, Activation> LIVE = new ConcurrentHashMap<>();
        private static final QueryInterface QUERY = Activation::query;
        private static final ReferenceCount ADD_REF = self -> find(self).references.incrementAndGet();
        private static final ReferenceCount RELEASE = self -> find(self).release();
        private static final Completed COMPLETED = (self, operation) -> find(self).complete(operation);
        private static final Memory VTABLE = vtable(QUERY, ADD_REF, RELEASE, COMPLETED);

        private final AtomicInteger references = new AtomicInteger(1);
        private final CompletableFuture<Pointer> result = new CompletableFuture<>();
        private final Memory params = new Memory(12);
        private final Memory variant = new Memory(Native.POINTER_SIZE == 8 ? 24 : 16);
        private final Memory handler = new Memory(Native.POINTER_SIZE);

        private Activation() {
            params.setInt(0, 1); // AUDIOCLIENT_ACTIVATION_TYPE_PROCESS_LOOPBACK
            params.setInt(4, (int) ProcessHandle.current().pid());
            params.setInt(8, 1); // PROCESS_LOOPBACK_MODE_EXCLUDE_TARGET_PROCESS_TREE
            variant.clear();
            variant.setShort(0, (short) 65); // PROPVARIANT with a VT_BLOB containing the activation parameters.
            variant.setInt(8, (int) params.size());
            variant.setPointer(Native.POINTER_SIZE == 8 ? 16 : 12, params);
            handler.setPointer(0, VTABLE);
            LIVE.put(Pointer.nativeValue(handler), this);
        }

        private static Pointer open() throws InterruptedException, ExecutionException, TimeoutException {
            var activation = new Activation();
            var operation = new PointerByReference();
            boolean transferred = false;
            try {
                check(Mmdevapi.INSTANCE.ActivateAudioInterfaceAsync(new WString("VAD\\Process_Loopback"),
                        IID_AUDIO_CLIENT, activation.variant, activation.handler, operation), "ActivateAudioInterfaceAsync");
                Pointer client = activation.result.get(5, TimeUnit.SECONDS);
                transferred = true;
                return client;
            } finally {
                if (!transferred && !activation.result.cancel(false) && !activation.result.isCompletedExceptionally()) {
                    WindowsScreenAudio.release(activation.result.getNow(null));
                }
                WindowsScreenAudio.release(operation.getValue());
                activation.release();
            }
        }

        private int complete(Pointer operation) {
            var unknown = new PointerByReference();
            var client = new PointerByReference();
            var activationResult = new IntByReference();
            try {
                if (result.isCancelled()) return 0;
                check(call(operation, 3, activationResult, unknown), "GetActivateResult");
                check(activationResult.getValue(), "IAudioClient activation");
                check(call(unknown.getValue(), 0, IID_AUDIO_CLIENT, client), "IAudioClient.QueryInterface");
                if (result.complete(client.getValue())) return 0;
                WindowsScreenAudio.release(client.getValue());
                return 0;
            } catch (RuntimeException | LinkageError error) {
                result.completeExceptionally(error);
                return E_FAIL;
            } finally {
                WindowsScreenAudio.release(unknown.getValue());
            }
        }

        private static Activation find(Pointer handler) {
            return LIVE.get(Pointer.nativeValue(handler));
        }

        private static int query(Pointer self, Pointer iid, Pointer value) {
            if (sameGuid(iid, IID_IUNKNOWN) || sameGuid(iid, IID_AGILE_OBJECT)
                    || sameGuid(iid, IID_COMPLETION_HANDLER)) {
                find(self).references.incrementAndGet();
                value.setPointer(0, self);
                return 0;
            }
            value.setPointer(0, null);
            return E_NOINTERFACE;
        }

        private int release() {
            int count = references.decrementAndGet();
            if (count == 0) {
                LIVE.remove(Pointer.nativeValue(handler), this);
                handler.close();
                variant.close();
                params.close();
            }
            return count;
        }

        private static Memory vtable(Callback... callbacks) {
            var table = new Memory((long) callbacks.length * Native.POINTER_SIZE);
            for (int i = 0; i < callbacks.length; i++) {
                table.setPointer((long) i * Native.POINTER_SIZE, CallbackReference.getFunctionPointer(callbacks[i]));
            }
            return table;
        }

        private interface QueryInterface extends StdCallLibrary.StdCallCallback {
            int invoke(Pointer self, Pointer iid, Pointer result);
        }

        private interface ReferenceCount extends StdCallLibrary.StdCallCallback {
            int invoke(Pointer self);
        }

        private interface Completed extends StdCallLibrary.StdCallCallback {
            int invoke(Pointer self, Pointer operation);
        }
    }

    private static boolean sameGuid(Pointer first, Pointer second) {
        return first.getLong(0) == second.getLong(0) && first.getLong(8) == second.getLong(8);
    }

    private static Memory guid(String value) {
        UUID uuid = UUID.fromString(value);
        long high = uuid.getMostSignificantBits();
        var guid = new Memory(16);
        guid.setInt(0, (int) (high >>> 32));
        guid.setShort(4, (short) (high >>> 16));
        guid.setShort(6, (short) high);
        guid.setLong(8, Long.reverseBytes(uuid.getLeastSignificantBits()));
        return guid;
    }

    private static int call(Pointer self, int method, Object... args) {
        Pointer address = self.getPointer(0).getPointer((long) method * Native.POINTER_SIZE);
        Object[] arguments = new Object[args.length + 1];
        arguments[0] = self;
        System.arraycopy(args, 0, arguments, 1, args.length);
        return Function.getFunction(address, Function.ALT_CONVENTION).invokeInt(arguments);
    }

    private static void release(Pointer self) {
        if (self != null) call(self, 2);
    }

    private static void check(int result, String operation) {
        if (result < 0) throw new IllegalStateException(operation + ": 0x" + Integer.toHexString(result));
    }

    private interface Ole32 extends StdCallLibrary {
        Ole32 INSTANCE = Native.load("ole32", Ole32.class);
        int CoInitializeEx(Pointer reserved, int apartment);
        void CoUninitialize();
    }

    private interface NtDll extends StdCallLibrary {
        NtDll INSTANCE = Native.load("ntdll", NtDll.class);
        int RtlGetVersion(Pointer version);
    }

    private interface Mmdevapi extends StdCallLibrary {
        Mmdevapi INSTANCE = Native.load("mmdevapi", Mmdevapi.class);
        int ActivateAudioInterfaceAsync(WString device, Pointer iid, Pointer params, Pointer handler,
                                        PointerByReference operation);
    }

    private interface Kernel32 extends StdCallLibrary {
        Kernel32 INSTANCE = Native.load("kernel32", Kernel32.class);
        Pointer CreateEventW(Pointer attributes, boolean manualReset, boolean initialState, WString name);
        int WaitForSingleObject(Pointer handle, int milliseconds);
        boolean CloseHandle(Pointer handle);
    }
}
