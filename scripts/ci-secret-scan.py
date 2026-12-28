import json
import sys
from pathlib import Path

from den_android_integration import secret_scan


def main():
    evidence = Path(sys.argv[1]).expanduser().resolve()
    findings = secret_scan(evidence)
    output = evidence / "secret-scan.json"
    output.write_text(json.dumps(findings, indent=2) + "\n")
    if findings:
        print(json.dumps(findings, indent=2))
        return 1
    print("secret-findings=0")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
