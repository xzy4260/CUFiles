"""Rebuild the font JNI libraries with NDK r28c. Supply the two official source tarballs locally."""
import concurrent.futures
import hashlib
import os
from pathlib import Path
import re
import subprocess
import sys
import tarfile

root = Path(__file__).resolve().parents[1]
work = root / 'build/font'
work.mkdir(parents=True, exist_ok=True)
tools = Path(os.environ['ANDROID_NDK_HOME']) / 'toolchains/llvm/prebuilt/linux-x86_64/bin'


def source(filename, digest):
    path = Path(filename)
    if hashlib.sha256(path.read_bytes()).hexdigest() != digest:
        raise ValueError(f'Unexpected source archive: {path}')
    with tarfile.open(path) as tar:
        out = work / tar.getnames()[0].split('/')[0]
        if not out.is_dir():
            tar.extractall(work, filter='data')
        return out


# https://download.savannah.gnu.org/releases/freetype/freetype-2.15.0.tar.xz
ft = source(sys.argv[1], '93cd47eb719c325107f2d3cf087d06299e944c3b48a40b55537302304dea1dd5')
# FreeType 2.15.0 reconstructs into a local directory entry. Set the shared
# glyf start as well, so the final loca value is relative like the preceding
# values. Publish the actual padded length, not the pre-transform estimate.
woff = ft / 'src/sfnt/sfwoff2.c'
original = woff.read_text()
if '/* CUFiles: synchronize reconstructed glyf offsets. */' not in original:
    before = '          if ( reconstruct_glyf( stream,'
    after = '          FT_TRACE4(( "Checksum = %09lx.\\n", checksum ));\n        }\n\n        else if ( table.Tag == TTAG_loca )'
    assert original.count(before) == original.count(after) == 1
    woff.write_text(original.replace(before, '          /* CUFiles: synchronize reconstructed glyf offsets. */\n'
        '          info->glyf_table->dst_offset = table.dst_offset;\n' + before).replace(after,
        '          table.dst_length = info->glyf_table->dst_length;\n' + after))
# https://deb.debian.org/debian/pool/main/b/brotli/brotli_1.2.1.orig.tar.gz
br = source(sys.argv[2], 'faa6efa5345f2a63076190f5f6e63454a881fa03696271775a30d59de7cd6e91')
licenses = root / 'app/src/main/assets/licenses'
licenses.mkdir(exist_ok=True, parents=True)
(licenses / 'FreeType.txt').write_text('Portions of this software are copyright © 1996-2026 The FreeType Project (www.freetype.org). All rights reserved.\nCUFiles modifies sfwoff2.c to synchronize glyf offsets and lengths.\n\n' + (ft / 'docs/FTL.TXT').read_text())
(licenses / 'Brotli.txt').write_bytes((br / 'LICENSE').read_bytes())
sources = [ft / path for path in re.findall(r'^  (src/\w+/\w+\.c)$', (ft / 'CMakeLists.txt').read_text(), re.M)]
sources += [ft / 'src/base/ftdebug.c', ft / 'src/base/ftsystem.c']
sources += sorted((br / 'c/common').glob('*.c')) + sorted((br / 'c/dec').glob('*.c'))
sources.append(root / 'app/src/main/cpp/font.c')
exports = work / 'exports.map'
exports.write_text('{ global: Java_com_cufiles_ui_font_FontEngine_*; local: *; };\n')
abis = {'arm64-v8a': 'aarch64-linux-android', 'armeabi-v7a': 'armv7a-linux-androideabi',
        'x86_64': 'x86_64-linux-android', 'x86': 'i686-linux-android'}
for abi in sys.argv[3:] or abis:
    cc = tools / (abis[abi] + '24-clang')
    out = root / 'app/src/main/jniLibs' / abi / 'libcufiles_font.so'
    out.parent.mkdir(exist_ok=True, parents=True)
    objects = work / abi
    objects.mkdir(exist_ok=True)

    def compile_source(src):
        obj = objects / (src.parent.name + '-' + src.stem + '.o')
        if obj.exists() and obj.stat().st_mtime > max(src.stat().st_mtime, Path(__file__).stat().st_mtime, woff.stat().st_mtime):
            return obj
        args = ['-DFT2_BUILD_LIBRARY', '-DFT_CONFIG_OPTION_USE_BROTLI', '-DFT_CONFIG_OPTION_SYSTEM_ZLIB'] if ft in src.parents else []
        if src.name == 'font.c':
            args += ['-Wall', '-Wextra', '-Werror']
        subprocess.run([cc, '-std=c11', '-Oz', '-fPIC', '-fvisibility=hidden', '-ffunction-sections',
                        '-fdata-sections', '-I', ft / 'include', '-I', br / 'c/include', *args, '-c', src, '-o', obj], check=True)
        return obj

    with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:
        units = list(pool.map(compile_source, sources))
    subprocess.run([cc, '-shared', '-o', out, *units, '-Wl,-soname,libcufiles_font.so', f'-Wl,--version-script={exports}',
                    '-Wl,-z,max-page-size=16384,-z,relro,-z,now,--no-undefined,--gc-sections,--exclude-libs,ALL',
                    '-lz', '-lm', '-latomic'], check=True)
    subprocess.run([tools / 'llvm-strip', '--strip-unneeded', out], check=True)
    print(abi, out.stat().st_size, hashlib.sha256(out.read_bytes()).hexdigest(), flush=True)
