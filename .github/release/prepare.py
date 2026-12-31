"""Resolve a successful Android run in this repository. Never accept a binary or URL as input."""
import hashlib
import io
import json
import os
from pathlib import Path
import re
import subprocess
from urllib.error import HTTPError
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener, urlopen
import zipfile


def require(ok, reason):
    if not ok:
        raise SystemExit(reason)


def get(endpoint):
    return json.loads(subprocess.check_output(['gh', 'api', f'repos/{repo}/{endpoint}']))


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def download(artifact):
    url = f"https://api.github.com/repos/{repo}/actions/artifacts/{artifact['id']}/zip"
    request = Request(url, headers={'Authorization': 'Bearer ' + os.environ['GH_TOKEN'],
                                    'Accept': 'application/vnd.github+json'})
    try:
        response = build_opener(NoRedirect).open(request, timeout=60)
    except HTTPError as error:
        if error.code != 302:
            raise
        target = error.headers['Location']
        require(urlsplit(target).scheme == 'https', 'Insecure artifact URL')
        # This separate request carries no GitHub authorization header.
        response = urlopen(target, timeout=120)
    with response:
        data = response.read(128 * 1024 * 1024 + 1)
    require(len(data) == artifact['size_in_bytes'] and
            'sha256:' + hashlib.sha256(data).hexdigest() == artifact['digest'], 'Artifact digest mismatch')
    with zipfile.ZipFile(io.BytesIO(data)) as archive:
        require(archive.namelist() == ['app-release-unsigned.apk'], 'Unexpected artifact contents')
        entry = archive.infolist()[0]
        require(entry.file_size <= 128 * 1024 * 1024, 'APK too large')
        return archive.read(entry)


repo = os.environ['GITHUB_REPOSITORY']
repo_id = int(os.environ['GITHUB_REPOSITORY_ID'])
run_id = os.environ['ANDROID_RUN_ID']
require(re.fullmatch(r'[1-9][0-9]*', run_id), 'Invalid Android run ID')
run = get(f'actions/runs/{run_id}')
require(run['repository']['id'] == run['head_repository']['id'] == repo_id and
        run['workflow_id'] == get('actions/workflows/android.yml')['id'] and
        run['path'] == '.github/workflows/android.yml' and run['id'] == int(run_id) and
        run['event'] in ('push', 'workflow_dispatch') and run['status'] == 'completed' and
        run['conclusion'] == 'success', 'Not a successful Android run in this repository')
sha, number, attempt = run['head_sha'], run['run_number'], run['run_attempt']
require(re.fullmatch(r'[0-9a-f]{40}', sha) and number > 0 and attempt > 0, 'Invalid source metadata')
require(os.getenv('EXPECTED_ATTEMPT', '') in ('', str(attempt)), 'Source run was re-run')
key = f'CUFiles-{number}-{sha}-unsigned'
names = {f'{key}-attempt-{attempt}'}
if attempt == 1:
    names.add(key)  # First public build predates per-attempt artifact names.
artifacts = get(f'actions/runs/{run_id}/artifacts?per_page=100')['artifacts']
matches = [a for a in artifacts if not a['expired'] and a['name'] in names]
require(len(matches) == 1, 'No unique live artifact for this run and attempt')
item = matches[0]
source = item['workflow_run']
require(source['id'] == int(run_id) and source['repository_id'] == repo_id and
        source['head_sha'] == sha, 'Artifact provenance mismatch')
apk = download(item)
with zipfile.ZipFile(io.BytesIO(apk)) as archive:
    dex = b''.join(archive.read(name) for name in archive.namelist() if re.fullmatch(r'classes\d*\.dex', name))
    require(all(v.encode() in dex for v in (repo, sha, str(number))), 'APK build metadata mismatch')
path = Path(os.environ['RUNNER_TEMP']) / 'unsigned.apk'
path.write_bytes(apk)
tools = Path(os.environ['ANDROID_HOME']) / 'build-tools'
build_tools = max((d for d in tools.iterdir() if re.fullmatch(r'\d+\.\d+\.\d+', d.name)),
                  key=lambda d: tuple(map(int, d.name.split('.'))))
badging = subprocess.check_output([build_tools / 'aapt2', 'dump', 'badging', path], text=True)
app = re.search(r"^package: name='com\.cufiles' versionCode='[0-9]+' versionName='([0-9]+\.[0-9]+\.[0-9]+)'", badging)
require(app and 'application-debuggable' not in badging, 'Unexpected package or version')
version = app[1]
build = str(number) if attempt == 1 else f'{number}.{attempt}'
values = {'TAG': f'build-{build}', 'BUILD': build, 'COMMIT': sha, 'VERSION': version,
          'SOURCE_RUN': run_id, 'BUILD_TOOLS': build_tools, 'APK_NAME': f'CUFiles-{version}-run{build}.apk'}
with open(os.environ['GITHUB_ENV'], 'a', encoding='utf-8') as out:
    for name, value in values.items():
        print(f'{name}={value}', file=out)
print(f"Verified Android #{build} at {sha}, artifact {item['id']}, APK SHA-256 {hashlib.sha256(apk).hexdigest()}")
