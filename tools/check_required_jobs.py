"""Fail the protected build check unless all required jobs completed successfully."""
import os
import sys


def valid_results(unit_tests, debug_apk, optimized_apk, ref_type):
    if unit_tests != "success" or optimized_apk != "success":
        return False
    return debug_apk == "success" or (ref_type == "tag" and debug_apk == "skipped")


if __name__ == "__main__":
    results = [os.environ.get(name, "") for name in ("UNIT_RESULT", "DEBUG_RESULT", "OPTIMIZED_RESULT", "REF_TYPE")]
    if not valid_results(*results):
        print(f"Required CI jobs did not pass: {results}", file=sys.stderr)
        sys.exit(1)
