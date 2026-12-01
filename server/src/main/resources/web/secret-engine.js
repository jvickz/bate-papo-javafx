const encoder = new TextEncoder();
const decoder = new TextDecoder("utf-8", {fatal: true, ignoreBOM: true});
const maxPayloadBytes = 8000;
const maxWireBytes = Math.floor((16384 - 5) * 3 / 4);
const mediaFlag = 0x8000;
const maxFilename = 120;
const maxImagePixels = 8000000;
const photoLimit = 5000000;
const videoLimit = 15000000;
const failText = "Não foi possível autenticar a conversa.";
let compiled;

async function loadModule() {
    if (!compiled) {
        compiled = (async () => {
            const response = await fetch(new URL("./secret-engine.wasm", import.meta.url), {
                credentials: "omit", redirect: "error"
            });
            if (!response.ok) throw new Error("Não foi possível carregar a criptografia.");
            return WebAssembly.compile(await response.arrayBuffer());
        })().catch(error => {
            compiled = undefined;
            throw error;
        });
    }
    return compiled;
}

function validateText(text) {
    if (typeof text !== "string" || !text.trim() || [...text].length > 2000 ||
        /[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f-\u009f]/u.test(text)) {
        throw new Error("Escreva de 1 a 2000 caracteres.");
    }
}

function secretMediaType(name) {
    if (typeof name !== "string" || name.length > maxFilename ||
        /[\\/:*?"<>|\u0000-\u001f\u007f-\u009f\uD800-\uDFFF\p{Cf}]/u.test(name)) {
        throw new Error("Use um nome de arquivo válido de até 120 caracteres.");
    }
    const lowercase = name.toLowerCase();
    if (lowercase.endsWith(".jpg") || lowercase.endsWith(".jpeg")) return "image/jpeg";
    if (lowercase.endsWith(".png")) return "image/png";
    if (lowercase.endsWith(".mp4")) return "video/mp4";
    throw new Error("Escolha uma foto JPG/PNG ou um vídeo MP4.");
}

export function secretMediaLimit(name) {
    return secretMediaType(name) === "video/mp4" ? videoLimit : photoLimit;
}

function validateMediaSize(name, length) {
    const limit = secretMediaLimit(name);
    if (!Number.isInteger(length) || length < 1) throw new Error("O arquivo está vazio.");
    if (length > limit) throw new Error("Arquivo grande demais. Limite de " + limit / 1000000 + " MB.");
}

function boundedImage(width, height) {
    return width > 0 && height > 0 && width * height <= maxImagePixels;
}

function validJpeg(view) {
    if (view.byteLength < 4 || view.getUint16(0) !== 0xffd8) return false;
    let offset = 2;
    while (offset + 1 < view.byteLength && view.getUint8(offset++) === 0xff) {
        while (offset < view.byteLength && view.getUint8(offset) === 0xff) offset++;
        if (offset + 2 >= view.byteLength) return false;
        const marker = view.getUint8(offset++);
        if (marker === 0xda || marker === 0xd9 || marker === 0) return false;
        if (marker === 1 || (marker >= 0xd0 && marker <= 0xd7)) continue;
        const length = view.getUint16(offset);
        if (length < 2 || offset + length > view.byteLength) return false;
        if (marker >= 0xc0 && marker <= 0xcf && ![0xc4, 0xc8, 0xcc].includes(marker)) {
            return length >= 11 && boundedImage(view.getUint16(offset + 5), view.getUint16(offset + 3));
        }
        offset += length;
    }
    return false;
}

export function validateSecretMedia(name, bytes) {
    validateMediaSize(name, bytes.length);
    const mime = secretMediaType(name);
    const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    const valid = mime === "video/mp4" ? view.byteLength >= 16 && view.getUint32(4) === 0x66747970
        : mime === "image/jpeg" ? validJpeg(view)
        : view.byteLength >= 33 && view.getUint32(0) === 0x89504e47 && view.getUint32(4) === 0x0d0a1a0a &&
            view.getUint32(8) === 13 && view.getUint32(12) === 0x49484452 &&
            boundedImage(view.getUint32(16), view.getUint32(20));
    if (!valid) throw new Error("Use uma foto JPG/PNG de até 8 megapixels ou um vídeo MP4 compatível.");
    return mime;
}

/** One isolated Mbed TLS instance per conversation; no persistent client state. */
export async function createSecretEngine({host, room, key, media = false}) {
    if (typeof host !== "boolean" || !/^[a-f0-9]{32}$/u.test(room) ||
        !(key instanceof Uint8Array) || key.length !== 32) throw new Error("Convite inválido.");
    let tls, closed = false, pending = new Uint8Array(), messages = [];
    let incoming = null, outgoingBytes = 0;
    const instance = await WebAssembly.instantiate(await loadModule(), {
        browser: {random(pointer, length) {
            const bytes = new Uint8Array(tls.memory.buffer, pointer, length);
            for (let offset = 0; offset < length; offset += 65536) {
                crypto.getRandomValues(bytes.subarray(offset, offset + 65536));
            }
        }}
    });
    tls = instance.exports;
    tls._initialize();
    const pointer = tls.wc_buffer();
    const scratch = length => new Uint8Array(tls.memory.buffer, pointer, length);

    function close() {
        if (closed) return;
        closed = true;
        try { tls.wc_free(); }
        finally {
            new Uint8Array(tls.memory.buffer).fill(0);
            pending.fill(0);
            pending = new Uint8Array();
            incoming?.data.fill(0);
            incoming = null;
            outgoingBytes = 0;
            for (const message of messages) {
                if (typeof message !== "string") message.data.fill(0);
            }
            messages = [];
        }
    }
    function check(code) {
        if (code < 0) throw new Error(failText);
        return code;
    }
    function enqueue(message) {
        if (messages.length >= 64) throw new Error("Excesso de mensagens.");
        messages.push(message);
    }
    function receiveMedia(payload) {
        if (!incoming) {
            if (payload.length <= 4 || payload.length > 4 + maxFilename * 3) throw new Error(failText);
            const size = new DataView(payload.buffer, payload.byteOffset, payload.byteLength).getUint32(0);
            const name = decoder.decode(payload.subarray(4));
            validateMediaSize(name, size);
            incoming = {name, data: new Uint8Array(size), offset: 0};
            return;
        }
        const {name, data, offset} = incoming;
        if (payload.length > data.length - offset) throw new Error(failText);
        data.set(payload, offset);
        incoming.offset += payload.length;
        if (incoming.offset === data.length) {
            let mime;
            try { mime = validateSecretMedia(name, data); }
            catch {
                // The authenticated frame was valid. Discard only the unreadable file.
                data.fill(0);
                incoming = null;
                return;
            }
            enqueue({name, mime, data});
            incoming = null;
        }
    }
    function pump() {
        if (!tls.wc_ready()) check(tls.wc_handshake());
        if (!tls.wc_ready()) return;
        let length;
        while ((length = check(tls.wc_read())) > 0) {
            const bytes = new Uint8Array(pending.length + length);
            bytes.set(pending);
            bytes.set(scratch(length), pending.length);
            scratch(length).fill(0);
            pending.fill(0);
            let offset = 0;
            try {
                while (offset + 2 <= bytes.length) {
                    const header = bytes[offset] * 256 + bytes[offset + 1];
                    const mediaFrame = (header & mediaFlag) !== 0;
                    const size = header & (mediaFlag - 1);
                    if (!size || size > maxPayloadBytes || (mediaFrame && !media)) throw new Error(failText);
                    if (offset + size + 2 > bytes.length) break;
                    const payload = bytes.subarray(offset + 2, offset + size + 2);
                    if (mediaFrame) {
                        receiveMedia(payload);
                    } else {
                        const text = decoder.decode(payload);
                        validateText(text);
                        enqueue(text);
                    }
                    offset += size + 2;
                }
                pending = bytes.slice(offset);
            } finally { bytes.fill(0); }
        }
    }
    function checkReady() {
        if (closed || !tls.wc_ready()) throw new Error("Aguarde a conexão.");
    }
    function writeFrame(bytes, flag = 0) {
        try {
            const header = bytes.length | flag;
            const frame = scratch(bytes.length + 2);
            frame[0] = header >>> 8;
            frame[1] = header & 255;
            frame.set(bytes, 2);
            check(tls.wc_write(frame.length));
        } catch (error) { close(); throw error; }
    }
    try {
        const identity = encoder.encode("wavecove/secret/v1/" + room);
        scratch(32).set(key);
        scratch(32 + identity.length).set(identity, 32);
        check(tls.wc_start(host ? 1 : 0, identity.length));
        pump();
    } catch (error) { close(); throw error; }

    return {
        isReady() { return !closed && Boolean(tls.wc_ready()); },
        receive(wire) {
            if (closed) throw new Error("Sala encerrada.");
            try {
                if (!(wire instanceof Uint8Array) || !wire.length || wire.length > maxWireBytes)
                    throw new Error("Registro inválido.");
                scratch(wire.length).set(wire);
                check(tls.wc_feed(wire.length));
                pump();
            } catch (error) { close(); throw error; }
        },
        send(text) {
            checkReady();
            validateText(text);
            const bytes = encoder.encode(text);
            try { writeFrame(bytes); }
            finally { bytes.fill(0); }
        },
        startMedia(name, size) {
            checkReady();
            if (!media || outgoingBytes) throw new Error("Envio de mídia indisponível.");
            validateMediaSize(name, size);
            const filename = encoder.encode(name);
            const header = new Uint8Array(4 + filename.length);
            new DataView(header.buffer).setUint32(0, size);
            header.set(filename, 4);
            try {
                writeFrame(header, mediaFlag);
                outgoingBytes = size;
            } finally {
                filename.fill(0);
                header.fill(0);
            }
        },
        sendMediaChunk(bytes) {
            checkReady();
            if (!(bytes instanceof Uint8Array) || !bytes.length || bytes.length > maxPayloadBytes ||
                bytes.length > outgoingBytes) throw new Error("Parte do anexo inválida.");
            writeFrame(bytes, mediaFlag);
            outgoingBytes -= bytes.length;
        },
        takeMessages() {
            const batch = messages;
            messages = [];
            return batch;
        },
        takeOutput() {
            if (closed) return new Uint8Array();
            const size = tls.wc_output();
            return scratch(size).slice();
        },
        close
    };
}
