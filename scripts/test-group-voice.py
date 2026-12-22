"""Exercise the signed-in group call with three isolated Edge sessions and synthetic microphones."""
from contextlib import ExitStack
import argparse
import queue
import subprocess
import tempfile
import threading
from pathlib import Path
import os
import runpy
import secrets
import time

from playwright.sync_api import expect, sync_playwright

web = runpy.run_path(str(Path(__file__).with_name("test-web.py")))
capture_peers = """
window.testVoicePeers = [];
const NativePeer = window.RTCPeerConnection;
window.RTCPeerConnection = class extends NativePeer {
    constructor(...args) {
        super(...args);
        window.testVoicePeers.push(this);
        this.restarts = 0;
        this.dropCandidates = !!window.dropFirstIce;
        this.addEventListener("icecandidate", event => {
            if (this.dropCandidates && event.candidate) event.stopImmediatePropagation();
        });
    }
    restartIce() {
        this.restarts++;
        this.dropCandidates = false;
        super.restartIce();
    }
    async setRemoteDescription(description) {
        if (this.remoteDescription) this.dropCandidates = false;
        else this.dropCandidates = !!window.dropFirstIce;
        await super.setRemoteDescription(description);
    }
};
// Only the test page's generated canvas is shared. Never capture the real desktop.
navigator.mediaDevices.getDisplayMedia = async () => {
    const canvas = document.createElement("canvas");
    canvas.width = 320;
    canvas.height = 180;
    const ctx = canvas.getContext("2d");
    const draw = () => { ctx.fillStyle = "#00ff00"; ctx.fillRect(0, 0, 320, 180); };
    draw();
    const timer = setInterval(draw, 80);
    const stream = canvas.captureStream(12);
    const track = stream.getVideoTracks()[0];
    const stop = track.stop.bind(track);
    track.stop = () => { clearInterval(timer); stop(); };
    return stream;
};
"""
inbound = """async () => {
  let total = 0;
  for (const pc of window.testVoicePeers) {
    if (pc.connectionState !== "connected") continue;
    const stats = await pc.getStats();
    if ([...stats.values()].some(s => s.type === 'inbound-rtp' && s.kind === 'audio' &&
        s.packetsReceived > 0 && s.totalAudioEnergy > 0)) total++;
  }
  return total;
}"""


def check_audio(page, count):
    deadline = time.monotonic() + 35
    while time.monotonic() < deadline:
        if page.evaluate(inbound) == count:
            return
        page.wait_for_timeout(250)
    raise AssertionError(f"Expected {count} remote audio streams, got {page.evaluate(inbound)}")



def join_call(page):
    enter = page.get_by_role("button", name="Entrar na chamada", exact=True)
    enter.click()
    people = page.locator(".conference-people li").first
    retry = page.get_by_text("Aguarde um instante antes de entrar novamente.", exact=True)
    expect(people.or_(retry).first).to_be_visible()
    if retry.is_visible():
        # The server limits repeat joins on the same connection to one every three seconds.
        time.sleep(3.1)
        enter.click()
        expect(people).to_be_visible()


def expect_screen(page, owner, color):
    page.wait_for_function("""([owner, color]) => {
      const video = [...document.querySelectorAll(".conference-screens figure")]
          .find(el => el.dataset.owner === owner)?.querySelector("video");
      if (!video || video.readyState < 2 || !video.videoWidth) return false;
      const canvas = document.createElement("canvas");
      canvas.width = canvas.height = 1;
      const ctx = canvas.getContext("2d");
      ctx.drawImage(video, 0, 0, 1, 1);
      const [r, g] = ctx.getImageData(0, 0, 1, 1).data;
      return color === 'red' ? r > 180 && g < 70 : g > 180 && r < 70;
    }""", arg=[owner, color], timeout=35000)


def check_windows(url, jar, host, pages, browser_name):
    name = "Desktop_" + secrets.token_hex(3)
    response = host.request.post(url + "/accounts/register", data={
        "username": name, "password": secrets.token_urlsafe(24)
    })
    assert response.ok
    token = response.json()["token"]
    host.locator("#member-name").fill(name)
    host.locator("#member-form button").click()
    expect(host.locator("#group-members")).to_contain_text(name)
    groups = host.request.get(url + "/groups", headers={
        "Authorization": "Bearer " + token, "X-Wavecove-Channel-Types": "1"
    }).json()
    channels = next(g for g in groups if g["name"] == "Equipe de voz")["channels"]
    channel = next(c["id"] for c in channels if c["type"] == "voice")
    for page in pages[:-1]:
        page.get_by_role("button", name="Sair da chamada", exact=True).click()
    java = Path(web["java_launcher"]())
    jar = jar.resolve()
    classpath = os.pathsep.join(map(str, [jar, jar.parent / "lib/*"]))
    source = Path(__file__).parent / "test-support/ConferenceDesktopPeer.java"
    with tempfile.TemporaryDirectory(prefix="wavecove-conf-") as classes:
        subprocess.run([java.with_name("javac.exe"), "-encoding", "UTF-8", "-cp", classpath, "-d", classes, source], check=True)
        proc = subprocess.Popen([java, "-cp", classes + os.pathsep + classpath,
            "br.com.wavecove.client.ConferenceDesktopPeer", url, name, channel, str(len(pages) - 1), browser_name],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)
        result = queue.Queue()
        def read_output():
            for line in proc.stdout:
                result.put(line.strip())
            result.put("NATIVE_PEER_EXITED")
        threading.Thread(target=read_output, daemon=True).start()
        def command(text):
            proc.stdin.write(text + "\n")
            proc.stdin.flush()
        try:
            command(token)
            command("solo")
            assert result.get(timeout=45) == "WINDOWS_SOLO", "Windows did not join the empty voice channel"
            command("share")
            assert result.get(timeout=60) == "WINDOWS_PREVIEW_OK", "Windows solo preview did not show the selected screen"
            for page in pages[:-1]:
                join_call(page)
                expect_screen(page, name, "red")
            command("audio")
            assert result.get(timeout=55) == "WINDOWS_AUDIO_OK", "Windows did not receive audio from each browser"
            for page in pages[:-1]:
                check_audio(page, len(pages) - 1)
            for page in pages[:-1]:
                page.get_by_role("button", name="Sair da chamada", exact=True).click()
            command("solo")
            assert result.get(timeout=45) == "WINDOWS_SOLO", "The Windows presenter did not stay in the channel"
            for page in pages[:-1]:
                join_call(page)
                expect_screen(page, name, "red")
            host.get_by_role("button", name="Compartilhar tela", exact=True).click()
            host.get_by_role("dialog", name="Compartilhar tela na chamada do grupo").get_by_role(
                "button", name="Escolher tela", exact=True).click()
            expect_screen(pages[1], browser_name, "green")
            command("receive")
            assert result.get(timeout=60) == "WINDOWS_VIDEO_OK", "Windows failed to render the browser screen"
            # Join while both parties are presenting, then stop each independently.
            join_call(pages[-1])
            for page in pages:
                check_audio(page, len(pages))
            expect_screen(pages[-1], name, "red")
            expect_screen(pages[-1], browser_name, "green")
            host.get_by_role("button", name="Parar compartilhamento", exact=True).click()
            for page in pages:
                expect(page.locator(f'figure[data-owner="{browser_name}"]')).to_have_count(0)
                expect_screen(page, name, "red")
            command("stop")
            assert result.get(timeout=45) == "WINDOWS_STOPPED", "Windows did not close its own preview"
            for page in pages:
                expect(page.locator(f'figure[data-owner="{name}"]')).to_have_count(0)
                check_audio(page, len(pages))
            command("close")
            assert proc.wait(timeout=12) == 0
        finally:
            if proc.poll() is None:
                proc.kill()
            proc.wait()
        print("OK: Windows previewed its screen alone. Browsers decoded it on join and after everyone left and returned. Windows decoded the browser screen. Stopping either share preserved audio.")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--desktop-jar", type=Path)
    options = parser.parse_args()
    expect.set_options(timeout=15000)
    edge = Path(os.environ["PROGRAMFILES(X86)"]) / "Microsoft/Edge/Application/msedge.exe"
    with web["local_server"](web["DEFAULT_JAR"]) as url, sync_playwright() as engine, ExitStack() as stack:
        browser = engine.chromium.launch(executable_path=str(edge), args=[
            "--use-fake-device-for-media-stream", "--use-fake-ui-for-media-stream",
            "--autoplay-policy=no-user-gesture-required"
        ])
        stack.callback(browser.close)
        pages = []
        names = ["Voz_" + secrets.token_hex(3) for _ in range(3)]
        for name in names:
            ctx = browser.new_context(permissions=["microphone"], viewport={"width": 1200, "height": 850})
            stack.callback(ctx.close)
            ctx.add_init_script(capture_peers)
            page = ctx.new_page()
            page.goto(url)
            web["account"](page, name, secrets.token_urlsafe(20), register=True)
            pages.append(page)

        host = pages[0]
        host.locator(".group-create > summary").click()
        host.locator("#group-name").fill("Equipe de voz")
        host.locator("#group-form button").click()
        expect(web["group_button"](host, "Equipe de voz")).to_have_attribute("aria-current", "page")
        host.locator(".create-channel > summary").click()
        host.locator("#channel-type").select_option("voice")
        host.locator("#channel-name").fill("Reunião")
        host.locator("#channel-create").click()
        expect(host.locator("#channel-title")).to_contain_text("Reunião")
        for page, name in zip(pages[1:], names[1:]):
            expect(web["group_button"](page, "Equipe de voz")).to_have_count(0)
            host.locator("#member-name").fill(name)
            host.locator("#member-form button").click()
            expect(web["group_button"](page, "Equipe de voz")).to_have_count(1)
            web["group_button"](page, "Equipe de voz").click()
            page.locator("#channels button", has_text="Reunião").click()
            expect(page.locator("#group-members")).to_contain_text(names[0])
        # Lose the first exchange of ICE candidates for one pair only.
        # Real WebRTC must establish audio on the same peers after a restart.
        for page in pages[:2]:
            page.evaluate("window.dropFirstIce = true")
        for i, page in enumerate(pages):
            join_call(page)
            if i == 1:
                for participant in pages[:2]:
                    check_audio(participant, 1)
                    participant.evaluate("window.dropFirstIce = false")
                assert page.evaluate("testVoicePeers[0].restarts === 1")
            expect(page.locator("#channel-voice")).to_contain_text(names[i])
        for page in pages:
            check_audio(page, 2)
        host.get_by_role("button", name="Silenciar", exact=True).click()
        assert host.evaluate("testVoicePeers.every(pc => pc.getSenders().every(s => !s.track || !s.track.enabled))")
        host.get_by_role("button", name="Ativar microfone", exact=True).click()
        pages[2].get_by_role("button", name="Sair da chamada", exact=True).click()
        for page in pages[:2]:
            expect(page.locator("#channel-voice")).not_to_contain_text(names[2])
            check_audio(page, 1)
        if options.desktop_jar:
            check_windows(url, options.desktop_jar, host, pages, names[0])
        print("OK: three microphones, six inbound audio streams, mute, leave and continued two-way audio.")


if __name__ == "__main__":
    main()
