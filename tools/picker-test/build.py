"""Build this standalone app using Android SDK tools and a separate local test key."""
from pathlib import Path
import hashlib
import os
import subprocess as sp
import sys
import tempfile
import zipfile

src = Path(__file__).resolve().parent
sdk = Path(os.getenv('ANDROID_HOME', Path.home() / 'Android/Sdk'))
bt = sdk / 'build-tools' / os.getenv('BUILD_TOOLS', '37.0.0')
jar = sdk / 'platforms/android-36/android.jar'
out = Path(sys.argv[1] if len(sys.argv) > 1 else 'CUFiles-PickerTest-1.0.apk').resolve()
out.parent.mkdir(exist_ok=True, parents=True)
key = Path(os.getenv('PICKER_KEY', Path.home() / '.android/cufiles-picker-test.jks'))
key.parent.mkdir(exist_ok=True, parents=True)
os.environ.setdefault('PICKER_TEST_PASS', 'android')
run = sp.check_call
if not key.exists():
    run(['keytool', '-genkeypair', '-keystore', key, '-storepass:env', 'PICKER_TEST_PASS',
         '-alias', 'picker', '-keyalg', 'RSA', '-dname', 'CN=CUFiles Picker Test', '-validity', '10000'])
    key.chmod(0o600)
with tempfile.TemporaryDirectory() as tmp:
    d = Path(tmp)
    run([bt/'aapt2','compile','--dir',src/'res','-o',d/'resources.zip'])
    run([bt/'aapt2','link','--manifest',src/'AndroidManifest.xml','-I',jar,'-o',d/'app.apk',d/'resources.zip'])
    run(['javac','-encoding','UTF-8','--release','11','-classpath',jar,'-d',d,*src.glob('*.java')])
    run([bt/'d8','--release','--min-api','24','--lib',jar,'--output',d,*d.rglob('*.class')])
    with zipfile.ZipFile(d/'app.apk','a') as z:
        z.write(d/'classes.dex','classes.dex')
    run([bt/'zipalign','-f','-P','16','4',d/'app.apk',d/'aligned.apk'])
    run([bt/'apksigner','sign','--ks',key,'--ks-pass','env:PICKER_TEST_PASS','--v4-signing-enabled','false',
         '--out',out,d/'aligned.apk'])
run([bt/'zipalign','-c','-P','16','4',out])
run([bt/'apksigner','verify','--verbose',out])
print(out, out.stat().st_size, hashlib.sha256(out.read_bytes()).hexdigest())
