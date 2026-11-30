#!/usr/bin/env python3
"""Extract the pinned upstream ARM64 JNI library; no network access or Rust build."""
import argparse
import hashlib
from pathlib import Path
import sys
import zipfile

APK_SHA256 = 'c95210f8b7cceff6951052f03a6a64e11687aff44a7298e00940670598c279d3'
LIB_SHA256 = 'a94e057ceb9a031262361ae86f56e4a7afc6f7515bade8fa61acec2b60905ecb'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('upstream_apk', type=Path)
    args = parser.parse_args()
    apk = args.upstream_apk.read_bytes()
    if hashlib.sha256(apk).hexdigest() != APK_SHA256:
        sys.exit('APK checksum mismatch; no files written.')
    with zipfile.ZipFile(args.upstream_apk) as archive:
        library = archive.read('lib/arm64-v8a/libaw_server.so')
    if hashlib.sha256(library).hexdigest() != LIB_SHA256:
        sys.exit('Native library checksum mismatch; no files written.')
    dest = Path(__file__).resolve().parents[1] / 'mobile/src/main/jniLibs/arm64-v8a/libaw_server.so'
    dest.parent.mkdir(parents=True, exist_ok=True)
    dest.write_bytes(library)
    print('Verified official APK and extracted pinned ARM64 library.')


if __name__ == '__main__':
    main()
