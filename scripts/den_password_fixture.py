import argparse
import base64
import os
import shlex
import socket
import subprocess
import time
from pathlib import Path


def run_command(args, input_text=None):
    result = subprocess.run(
        args,
        input=input_text,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        check=False,
    )
    if result.returncode != 0:
        raise RuntimeError(f"command failed ({result.returncode}): {result.stdout.strip()}")
    return result.stdout


def sudo(args, input_text=None):
    return run_command(["sudo", "-n", *args], input_text)


def stop_existing(directory):
    pid_path = directory / "sshd.pid"
    if not pid_path.is_file():
        return False
    try:
        pid = int(pid_path.read_text().strip())
        cmdline = Path(f"/proc/{pid}/cmdline").read_bytes().replace(b"\0", b" ").decode()
    except (ValueError, FileNotFoundError, ProcessLookupError):
        pid_path.unlink(missing_ok=True)
        return False
    config_path = str(directory / "sshd_config")
    if "sshd" not in cmdline or config_path not in cmdline:
        raise RuntimeError(f"refusing to stop unrelated process {pid}")
    sudo(["kill", str(pid)])
    for _ in range(50):
        if not Path(f"/proc/{pid}").exists():
            pid_path.unlink(missing_ok=True)
            return True
        time.sleep(0.1)
    sudo(["kill", "-9", str(pid)])
    pid_path.unlink(missing_ok=True)
    return True


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--directory", type=Path, required=True)
    parser.add_argument("--host", default="10.10.10.13")
    parser.add_argument("--port", type=int, default=22222)
    parser.add_argument("--user", default="denandroid")
    parser.add_argument("--stop", action="store_true")
    args = parser.parse_args()
    if socket.gethostname() != "den-d":
        raise RuntimeError("password fixture must run only inside den-d")
    directory = args.directory.expanduser().resolve()
    if args.stop:
        stopped = stop_existing(directory)
        print(f"fixture-stopped={str(stopped).lower()}")
        return 0

    directory.mkdir(parents=True, exist_ok=True)
    os.chmod(directory, 0o750)
    stop_existing(directory)
    password = base64.b64encode(os.urandom(24)).decode()
    if subprocess.run(
        ["id", "-u", args.user],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        check=False,
    ).returncode != 0:
        sudo(["useradd", "--create-home", "--shell", "/bin/bash", args.user])
    sudo(["chpasswd"], f"{args.user}:{password}\n")
    sudo(["mkdir", "-p", "/run/sshd"])

    private_key = directory / "ssh_host_ed25519_key"
    public_key = directory / "ssh_host_ed25519_key.pub"
    if not private_key.is_file():
        run_command([
            "ssh-keygen",
            "-q",
            "-t",
            "ed25519",
            "-N",
            "",
            "-f",
            str(private_key),
        ])
    os.chmod(private_key, 0o600)
    key_type, key_data = public_key.read_text().split()[:2]
    config = directory / "sshd_config"
    config.write_text(
        f"Port {args.port}\n"
        f"ListenAddress {args.host}\n"
        "ListenAddress 127.0.0.1\n"
        f"HostKey {private_key}\n"
        f"PidFile {directory / 'sshd.pid'}\n"
        "PasswordAuthentication yes\n"
        "KbdInteractiveAuthentication no\n"
        "ChallengeResponseAuthentication no\n"
        "AuthenticationMethods password\n"
        "UsePAM yes\n"
        "PermitRootLogin no\n"
        f"AllowUsers {args.user}\n"
        "AuthorizedKeysFile none\n"
        "AllowAgentForwarding no\n"
        "AllowTcpForwarding no\n"
        "X11Forwarding no\n"
        "PermitTunnel no\n"
        "PermitUserEnvironment no\n"
        "PrintMotd no\n"
        "PrintLastLog no\n"
        "StrictModes yes\n"
        "MaxAuthTries 3\n"
        "LoginGraceTime 10\n"
        "LogLevel ERROR\n"
    )
    sudo(["/usr/bin/sshd", "-t", "-f", str(config)])
    log_path = directory / "sshd.log"
    with log_path.open("ab") as log:
        process = subprocess.Popen(
            ["sudo", "-n", "/usr/bin/sshd", "-D", "-e", "-f", str(config)],
            stdout=log,
            stderr=subprocess.STDOUT,
            start_new_session=True,
        )
    for _ in range(100):
        if process.poll() is not None:
            raise RuntimeError(f"sshd exited: {log_path.read_text()[-2000:]}")
        try:
            with socket.create_connection(("127.0.0.1", args.port), timeout=0.2):
                break
        except OSError:
            time.sleep(0.1)
    else:
        stop_existing(directory)
        raise RuntimeError("sshd did not start listening")

    env_path = directory / "fixture.env"
    env_values = {
        "DEN_SSH_TEST_HOST": args.host,
        "DEN_SSH_TEST_PORT": str(args.port),
        "DEN_SSH_TEST_USERNAME": args.user,
        "DEN_SSH_TEST_PASSWORD": password,
        "DEN_SSH_TEST_HOST_KEY_TYPE": key_type,
        "DEN_SSH_TEST_HOST_KEY": key_data,
    }
    env_path.write_text(
        "".join(f"export {name}={shlex.quote(value)}\n" for name, value in env_values.items())
    )
    properties_path = directory / "den-password-e2e.properties"
    properties_path.write_text(
        f"host={args.host}\n"
        f"port={args.port}\n"
        f"username={args.user}\n"
        f"passwordBase64={base64.b64encode(password.encode()).decode()}\n"
        f"hostKey={key_type} {key_data}\n"
    )
    for path in (env_path, properties_path):
        os.chmod(path, 0o600)
    print(
        f"fixture-ready host={args.host} port={args.port} user={args.user} "
        f"directory={directory}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
