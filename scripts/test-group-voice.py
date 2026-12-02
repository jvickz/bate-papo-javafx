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
    constructor(...args) { super(...args); window.testVoicePeers.push(this); }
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



def check_windows(url, jar, host, pages):
    name = "Desktop_" + secrets.token_hex(3)
    response = host.request.post(url + "/accounts/register", data={
        "username": name, "password": secrets.token_urlsafe(24)
    })
    assert response.ok
    token = response.json()["token"]
    host.locator("#member-name").fill(name)
    host.locator("#member-form button").click()
    expect(host.locator("#group-members")).to_contain_text(name)
    groups = host.request.get(url + "/groups", headers={"Authorization": "Bearer " + token}).json()
    channel = next(g for g in groups if g["name"] == "Equipe de voz")["channels"][0]["id"]
    java = Path(web["java_launcher"]())
    jar = jar.resolve()
    classpath = os.pathsep.join(map(str, [jar, jar.parent / "lib/*"]))
    source = Path(__file__).parent / "test-support/ConferenceDesktopPeer.java"
    with tempfile.TemporaryDirectory(prefix="wavecove-conf-") as classes:
        subprocess.run([java.with_name("javac.exe"), "-encoding", "UTF-8", "-cp", classpath, "-d", classes, source], check=True)
        proc = subprocess.Popen([java, "-cp", classes + os.pathsep + classpath,
            "br.com.batepapo.client.ConferenceDesktopPeer", url, name, channel, str(len(pages) - 1)],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True)
        result = queue.Queue()
        threading.Thread(target=lambda: result.put(proc.stdout.readline().strip()), daemon=True).start()
        try:
            proc.stdin.write(token + "\n")
            proc.stdin.flush()
            assert result.get(timeout=55) == "WINDOWS_AUDIO_OK", "Windows did not receive audio from each browser"
            for page in pages[:-1]:
                check_audio(page, len(pages) - 1)
            # The newcomer offers to the native peer, exercising both negotiation roles.
            pages[-1].get_by_role("button", name="Participar da chamada", exact=True).click()
            for page in pages:
                check_audio(page, len(pages))
            proc.stdin.write("close\n")
            proc.stdin.flush()
            assert proc.wait(timeout=12) == 0
        finally:
            if proc.poll() is None:
                proc.kill()
            proc.wait()
        print("OK: Windows received each browser audio stream, browsers decoded the Windows tone.")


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
        expect(host.locator("#group-select option:checked")).to_have_text("Equipe de voz")
        panel = host.locator("#group-members-panel")
        if not panel.evaluate("node => node.open"):
            panel.locator("summary").click()
        for page, name in zip(pages[1:], names[1:]):
            expect(page.locator("#group-select option", has_text="Equipe de voz")).to_have_count(0)
            host.locator("#member-name").fill(name)
            host.locator("#member-form button").click()
            expect(page.locator("#group-select option", has_text="Equipe de voz")).to_have_count(1)
            page.locator("#group-select").select_option(label="Equipe de voz")
            expect(page.locator("#members")).to_contain_text(names[0])
        for i, page in enumerate(pages):
            action = "Iniciar chamada" if i == 0 else "Participar da chamada"
            page.get_by_role("button", name=action, exact=True).click()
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
            check_windows(url, options.desktop_jar, host, pages)
        print("OK: three microphones, six inbound audio streams, mute, leave and continued two-way audio.")


if __name__ == "__main__":
    main()
