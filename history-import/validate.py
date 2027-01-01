#!/usr/bin/env python3
"""Validate the local history-import data and reproducible rendering."""
import contextlib
import hashlib
import importlib.util
import io
import json
from pathlib import Path
import re
import subprocess
import tempfile

OUT = Path(__file__).resolve().parent
ROOT = OUT.parent

def load(name):
    return json.loads((OUT / name).read_text())

def main():
    snapshot = load('inventory-snapshot.json')
    manifest = load('manifest.json')
    assignments = load('assignments.json')
    additions = load('new-work-items.json')
    proposals = load('proposal.json')
    assert len({p['number'] for p in proposals}) == len(proposals) == 92
    aliases = load('aliases.json')['renamed_sources']
    original = {c['sha']:c for c in snapshot['commits']}
    resolved = {c['sha']:c for c in manifest['commits']}
    items = {i['number']:i for i in manifest['work_items']}
    assert len(original) == len(snapshot['commits']) == 573
    assert set(original) == set(resolved) == {a['sha'] for a in assignments}
    assert len(assignments) == len(original)
    assert sorted(items) == list(range(1,93))
    for proposal in proposals:
        item = items[proposal['number']]
        assert item['title'] == proposal['title'] and item['state'] == proposal['state']
        assert item['factory_ready'] is False
    assert len({i['id'] for i in items.values()}) == 92
    assert all(c['mapping_status']=='assigned' for c in resolved.values())
    assert all(c['primary_issue'] in items for c in resolved.values())
    for c in resolved.values():
        assert set(c['documentary_references']) <= items.keys()
        assert c['primary_issue'] not in c['documentary_references']
        for field in ['subject','body','paths','in_head','authored_at','committed_at']:
            assert c[field] == original[c['sha']][field]
    owners = [s for item in items.values() for s in item['commits']]
    assert len(owners)==len(set(owners))==573 and set(owners)==set(original)
    assert sum(c['in_head'] for c in resolved.values())==545
    for d in snapshot['documents']:
        assert hashlib.sha256(d['source_text'].encode()).hexdigest()==d['sha256']
        if d['parent']:
            assert d['parent'] in {s['id'] for s in snapshot['documents']}
    for old,new in aliases.items():
        assert not (ROOT/old).exists() and (ROOT/new).is_file()
    assert '70-http-revalidation.md' in (ROOT/'issues/26-jwt-without-http.md').read_text()
    assert '70-http-revalidation.md' in (ROOT/'issues/65-client-cache.md').read_text()
    assert (ROOT/'issues/70-http-revalidation.md').read_text().startswith('# 70.')
    assert (ROOT/'issues/71-conditional-responses.md').read_text().startswith('# 71.')
    # Preserve the import's renumbering evidence even before the separate prototype is merged.
    readmes = [OUT/'source-evidence/night-tide-readme.txt']
    current_readme = ROOT/'experiments/night-tide/README.md'
    if current_readme.exists():
        readmes.append(current_readme)
    for readme in readmes:
        assert '[71 · Conditional responses](../../issues/71-conditional-responses.md)' in readme.read_text()
    drafts=list((OUT/'drafts').glob('*.md'))
    assert len(drafts)==25
    markers=[]
    for p in drafts:
        text=p.read_text()
        marker=re.findall(r'<!-- okapi-history-import:(.*?) -->',text)
        assert len(marker)==1,p
        markers+=marker
        title=next(l for l in text.splitlines() if l.startswith('# '))
        assert 'E2' not in title,p
        for sha in re.findall(r'/commit/([0-9a-f]{40})',text):
            assert sha in original,(p,sha)
    assert len(markers)==len(set(markers))
    for item in additions:
        assert (OUT/item['draft']).exists()
    assert 'experiment/night-tide-e2-interpreters' in markers
    # Every linked local file must exist; issue fragment targets are explicit anchors.
    for p in OUT.rglob('*.md'):
        for target in re.findall(r'\]\(([^\s)]+)\)',p.read_text()):
            if re.match(r'[a-z]+:',target):
                continue
            name,_,fragment=target.partition('#')
            dest=(p.parent/name).resolve() if name else p
            assert dest.exists(),(p,target)
            if fragment and fragment.startswith('local-'):
                assert f'id="{fragment}"' in dest.read_text(),(p,target)
    # Verify that the entire frozen commit set still consists of local commit objects.
    result=subprocess.run(['git','cat-file','--batch-check=%(objectname) %(objecttype)'],
        cwd=ROOT,input='\n'.join(original)+'\n',text=True,capture_output=True,check=True)
    assert len(result.stdout.splitlines())==573
    assert all(line.endswith(' commit') for line in result.stdout.splitlines())
    actual=set(subprocess.check_output(['git','rev-list',snapshot['snapshot']['head']],cwd=ROOT,text=True).splitlines())
    assert actual=={c['sha'] for c in resolved.values() if c['in_head']}
    spec=importlib.util.spec_from_file_location('history_renderer',OUT/'build_inventory.py')
    module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)
    products=['titles-and-states.md','manifest.json','commits.md','issues.md','gaps.md','mapping-decisions.md','proposed-work-items.md']+[i['draft'] for i in additions]
    before={n:(OUT/n).read_bytes() for n in products}
    with contextlib.redirect_stdout(io.StringIO()):
        module.main()
    assert all((OUT/n).read_bytes()==content for n,content in before.items()),'Renderer is not deterministic'
    # Negative controls ensure an incomplete or duplicate mapping cannot produce output.
    for bad in [assignments[:-1],assignments+[assignments[0]]]:
        with tempfile.TemporaryDirectory(prefix='okapi-import-validation-') as tmp:
            temp=Path(tmp)
            for name in ['inventory-snapshot.json','new-work-items.json','aliases.json','proposal.json']:
                (temp/name).write_bytes((OUT/name).read_bytes())
            (temp/'assignments.json').write_text(json.dumps(bad))
            module.OUT=temp
            try:
                module.main()
            except AssertionError:
                pass
            else:
                raise AssertionError('Renderer accepted incomplete or duplicate assignments')
            assert not (temp/'manifest.json').exists()
    print('PASS: 573 commits assigned exactly once; 92 canonical issues; 25 unique drafts; preserved evidence; local links; deterministic regeneration; missing/duplicate-assignment controls.')

if __name__=='__main__':
    main()
