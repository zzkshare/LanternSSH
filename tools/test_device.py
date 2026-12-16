"""Test two mapped sites and one discovered site on a selected Android device."""

import argparse
import json
from pathlib import Path
import subprocess
import sys


APP = "dev.lantern.browser"
PIPE = "cache/lantern_input"
HERE = Path(__file__).resolve().parent


def main():
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument("serial", help="device serial from adb devices")
    adb = ["adb", "-s", args.parse_args().serial]

    def command(*arguments, timeout=20):
        result = subprocess.run(adb + list(arguments), check=True, capture_output=True, timeout=timeout)
        return result.stdout.decode("utf-8", errors="replace").strip()

    fixture = subprocess.Popen([sys.executable, str(HERE / "loopback.py")], stdout=subprocess.PIPE)
    reverse = None
    created = False
    sender = None
    try:
        data = json.loads(fixture.stdout.readline())
        reverse = command("reverse", "tcp:0", f"tcp:{data['port']}")
        if not reverse.isdecimal():
            raise RuntimeError("adb reverse could not allocate a port")
        command("shell", "run-as", APP, "mkfifo", PIPE)
        created = True
        command("shell", "run-as", APP, "chmod", "600", PIPE)
        if not command("shell", "run-as", APP, "ls", "-l", PIPE).startswith("prw-------"):
            raise RuntimeError("Private pipe unavailable")
        # Send only a disposable fixture password. Never put credentials in command arguments.
        sender = subprocess.Popen(
            adb + ["shell", "-T", f"run-as {APP} sh -c 'cat > {PIPE}'"],
            stdin=subprocess.PIPE, stdout=subprocess.DEVNULL,
        )
        sender.stdin.write(data["password"].encode("ascii"))
        sender.stdin.close()
        report = command(
            "shell", "am", "instrument", "-w",
            "-e", "host", "127.0.0.1", "-e", "sshPort", reverse,
            "-e", "auth", "password", "-e", "verifySaved", "true", "-e", "user", data["username"],
            "-e", "ports", f"{data['http1']},{data['http2']}",
            "-e", "extraPort", str(data["http3"]),
            "-e", "pin", data["fingerprint"],
            f"{APP}.test/{APP}.DeviceSmokeTest", timeout=150,
        )
        print(report)
        checks = ["INSTRUMENTATION_CODE: -1", "web0=200", "web1=200",
                  "relativeLinkAndBack=yes", "savedLogin=yes"]
        if "portPrompt=skipped-api-below-29" in report:
            print("API < 29: the add-port dialog test requires WindowInspector and was skipped.")
        else:
            checks += ["portCancelled=yes", "web2=200", "sameTunnel=yes", "resourcePrompt=yes",
                       "autoNamed=yes", "titlePreserved=yes", "errorTitleIgnored=yes"]
        missing = [check for check in checks if check not in report]
        if missing:
            raise RuntimeError("Missing acceptance checks: " + ", ".join(missing))
    finally:
        if sender and sender.poll() is None:
            sender.terminate()
            sender.wait(timeout=5)
        fixture.terminate()
        fixture.wait(timeout=5)
        if created:
            command("shell", "run-as", APP, "rm", PIPE)
        if reverse and reverse.isdecimal():
            command("reverse", "--remove", f"tcp:{reverse}")


if __name__ == "__main__":
    main()
