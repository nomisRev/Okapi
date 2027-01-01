#!/usr/bin/env python3
"""Publish the user-approved history import to nomisRev/Okapi, resumably.

Default: prepare local bodies only. --publish creates/updates issues and their
four attachment comments. Never pushes Git history or changes repository settings.
"""
import argparse
import hashlib
import json
from pathlib import Path
import posixpath
import re
import subprocess
import time
from urllib.parse import quote, urlsplit

OUT = Path(__file__).resolve().parent
REPO = 'nomisRev/Okapi'
BASE = 'https://github.com/' + REPO
STATE = OUT / 'publication.json'
PREPARED = OUT / 'publication-bodies'


def load(name):
    return json.loads((OUT/name).read_text())


def digest(text):
    return hashlib.sha256(text.encode()).hexdigest()


def save(state):
    tmp = STATE.with_suffix('.tmp')
    tmp.write_text(json.dumps(state,indent=2)+'\n')
    tmp.replace(STATE)


def api(method, endpoint, payload=None):
    command=['gh','api','--method',method,endpoint]
    if payload is not None:
        command+=['--input','-']
    result=subprocess.run(command,input=json.dumps(payload) if payload is not None else None,
                          text=True,capture_output=True)
    if result.returncode:
        raise RuntimeError(f'{method} {endpoint} failed: {result.stderr.strip()}')
    return json.loads(result.stdout) if result.stdout.strip() else None


def pages(endpoint):
    result=subprocess.run(['gh','api','--paginate','--slurp',endpoint],text=True,capture_output=True,check=True)
    return [entry for page in json.loads(result.stdout) for entry in page]


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('--publish',action='store_true')
    parser.add_argument('--verify',action='store_true')
    parser.add_argument('--audit',action='store_true')
    args=parser.parse_args()
    manifest=load('manifest.json'); snapshot=load('inventory-snapshot.json')
    proposals={p['number']:p for p in load('proposal.json')}
    items={i['number']:i for i in manifest['work_items']}
    commits={c['sha']:c for c in manifest['commits']}
    docs={d['id']:d for d in snapshot['documents']}
    additions={i['number']:i for i in load('new-work-items.json')}
    head=manifest['snapshot']['head']
    assert len(items)==len(proposals)==92
    assert sum(p['state']=='closed' for p in proposals.values())==65
    state=json.loads(STATE.read_text()) if STATE.exists() else dict(repository=REPO,snapshot=head,issues={},attachments={},phase='prepared')
    assert state['repository']==REPO and state['snapshot']==head
    expected_input=digest(json.dumps([manifest,proposals,additions],sort_keys=True))
    if state.get('input_digest'):
        assert state['input_digest']==expected_input,'Reviewed input changed; reconcile before resuming'
    state['input_digest']=expected_input
    # Source IDs are immutable, even when their canonical paths were renumbered.
    source_to_local={i['id']:n for n,i in items.items()}
    source_to_local.update({i['source']:n for n,i in items.items() if 'source' in i})
    for d in docs.values():
        if d['parent']:
            source_to_local[d['id']]=source_to_local[d['parent']]
    attachment_ids={d['id'] for d in docs.values() if d['parent']}
    issue_markers={n:f'<!-- okapi-history-import:{i["id"]} -->' for n,i in items.items()}

    def issue_link(n, label=None):
        label=label or f'local issue {n}'
        remote=state['issues'].get(str(n))
        return f'[{label}]({remote["url"]})' if remote else f'{label} (link pending during import)'

    def rewrite(text,source,final):
        # Avoid rewriting examples and historical patches inside fenced code.
        chunks=re.split(r'(^```[^\n]*\n.*?^```[^\n]*$)',text,flags=re.M|re.S)
        for k,chunk in enumerate(chunks):
            if chunk.startswith('```'):
                continue
            def link(match):
                label,target=match.group(1),match.group(2)
                if target.startswith(('#','http:','https:','mailto:','data:')):
                    return match.group(0)
                target=target.strip('<>')
                path,sep,fragment=target.partition('#')
                normalized=posixpath.normpath(posixpath.join(posixpath.dirname(source),path))
                if normalized in source_to_local:
                    n=source_to_local[normalized]
                    remote=state['issues'].get(str(n))
                    if normalized in attachment_ids and normalized in state['attachments']:
                        return f'[{label}]({state["attachments"][normalized]["url"]})'
                    if remote:
                        # Source headings need not survive the issue wrapper; link to the issue.
                        return f'[{label}]({remote["url"]})'
                    return f'{label} (local issue {n}; link pending during import)'
                # Preserve links to versioned code/designs, even before those objects are remote.
                url=BASE+'/blob/'+head+'/'+quote(normalized,safe='/')
                return f'[{label}]({url+("#"+fragment if sep else "")})'
            chunk=re.sub(r'\[([^\]]+)\]\(([^\s)]+)\)',link,chunk)
            # Plain local issue mentions become links too, without touching existing link text.
            if final:
                chunk=re.sub(r'(?<!\[)\b([Ii]ssues?)\s+#?(\d+)\b(?!\]\()',
                    lambda m:issue_link(int(m[2]),m[1]+' '+m[2]) if int(m[2]) in items else m[0],chunk)
            chunks[k]=chunk
        return ''.join(chunks)

    def related(n):
        refs=set(additions.get(n,{}).get('related',[]))
        # Shared historical commits connect primary owners to documentary associations.
        for c in commits.values():
            participants={c['primary_issue'],*c['documentary_references']}
            if n in participants:refs.update(participants-{n})
        # Preserve every issue-document relationship, including open plans without commits.
        if n<=71:
            source=items[n]['id'];text=docs[source]['source_text']
            for target in re.findall(r'\]\(([^\s)]+)\)',text):
                normalized=posixpath.normpath(posixpath.join(posixpath.dirname(source),target.split('#')[0]))
                if normalized in source_to_local:refs.add(source_to_local[normalized])
        refs.discard(n)
        return sorted(refs)

    def body(n,final):
        item=items[n];proposal=proposals[n]
        intro=[issue_markers[n],'> Historical import, reconstructed from repository documents and Git history.',
            f'> Local review ID: **{n}**. Outcome: **{proposal["kind"]}**.', '',
            '## Status and scope', '',proposal['reason'],'',
            '**Execution status:** This imported issue is not automatically ready for agent execution. Open plans and decisions need their own readiness criteria.', '',
            '## Historical record', '']
        if n<=71:
            d=docs[item['id']]
            text=re.sub(r'^# .*?\n','',d['source_text'],count=1).lstrip()
            intro += [rewrite(text,item['id'],final),'',
                f'Original source: `{item["id"]}`; state at capture: **{d["source_state"]}**.']
            if item.get('source')!=item['id']:
                intro += [f'Current canonical source: `{item["source"]}`. The original source identity is retained for import reconciliation.']
        else:
            intro += [additions[n]['scope']]
        intro += ['', '## Related issues', '']
        refs=related(n)
        intro += ['; '.join(issue_link(r,proposals[r]['title']) for r in refs)+'.' if refs else 'No separate related work item in this import.']
        intro += ['', '## Commits', '',
            'These commits are historical associations, not new test certifications. “Other ref” means the commit is absent from the captured main revision.','']
        if not item['commits']:
            intro += ['No primary implementation commit is assigned; this may be an open plan or a documented decision.']
        for sha in item['commits']:
            c=commits[sha]
            intro += [f'- [{sha}]({BASE}/commit/{sha}) — {c["subject"]} ({c["authored_at"][:10]}; {"snapshot main" if c["in_head"] else "other ref"}).']
        if item['references']:
            intro += ['', '### Additional documentary references','']
            for sha in item['references']:
                c=commits[sha]
                intro += [f'- [{sha}]({BASE}/commit/{sha}) — {c["subject"]}; primary history: {issue_link(c["primary_issue"])}.']
        attachments=[d for d in docs.values() if d['parent']==item['id']]
        if attachments:
            intro += ['', '## Attached historical material','']
            for d in attachments:
                remote=state['attachments'].get(d['id'])
                intro += [f'- [{d["id"]}]({remote["url"]})' if remote else f'- `{d["id"]}` — included as a comment during this import.']
        intro += ['', '## Provenance and evidence limits','',
            f'Captured main revision: `{head}`. Original local IDs are not assumed to be GitHub issue numbers.', '',
            'Historical test statements above are recorded claims; no historical CI logs were recovered or application tests rerun for this import. Closed research and reversed approaches do not imply production delivery.', '',
            'At publication preflight, Okapi’s only remote branch contained the separate README root `f236909c1fcd28895219e814981ec87186160c8a`. Full commit and source links are preserved, but code-history links may not resolve until the corresponding Git history is pushed. This import does not push code.']
        result='\n'.join(intro).rstrip()+'\n'
        if n == 5:
            result=result.replace('`\\u0085`', '`U+0085`')
        if n == 18:
            result=result.replace('`"a\\u0001b"`', '`a` + `U+0001` + `b`')
        assert len(result)<65000,(n,len(result))
        assert '<!-- okapi-history-import:' in result
        return result

    def attachment_body(d,final):
        marker=f'<!-- okapi-history-attachment:{d["id"]} -->'
        text=d['source_text']
        content='```diff\n'+text+'\n```' if d['id'].endswith('.diff') else rewrite(text,d['id'],final)
        result=f'{marker}\n## Historical attachment: {d["id"]}\n\nOriginal snapshot material; this is not a new review or authorization to apply the patch.\n\n{content}'
        assert len(result)<65000,(d['id'],len(result))
        return result

    PREPARED.mkdir(exist_ok=True)
    for n in sorted(items):
        (PREPARED/f'{n:02d}.md').write_text(body(n,len(state['issues'])==92))
    for d in docs.values():
        if d['parent']:(PREPARED/(Path(d['id']).name+'.comment.md')).write_text(attachment_body(d,len(state['issues'])==92))
    if not args.publish and not args.verify and not args.audit:
        save(state)
        print('Prepared 92 issue bodies and four attachment comments; all below GitHub body limits.',flush=True)
        return

    existing=pages(f'repos/{REPO}/issues?state=all&per_page=100')
    by_number={i['number']:i for i in existing if 'pull_request' not in i}
    for n,marker in issue_markers.items():
        matches=[i for i in by_number.values() if marker in (i.get('body') or '')]
        assert len(matches)<=1,('Duplicate import marker',n)
        if matches:
            i=matches[0];known=state['issues'].get(str(n))
            if known:assert known['number']==i['number'],('Remote mapping conflict',n)
            else:state['issues'][str(n)]=dict(number=i['number'],url=i['html_url'],phase='recovered')
        elif str(n) in state['issues']:
            raise RuntimeError(f'Previously recorded issue {n} is missing remotely')
        else:
            assert not any(i['title']==proposals[n]['title'] for i in by_number.values()),('Matching unmarked title; reconcile first',n)
    save(state)
    if args.audit:
        import difflib
        findings=[]
        for n in sorted(items):
            known=state['issues'].get(str(n))
            if not known or known['phase'] not in ('created','recovered'):continue
            current=by_number[known['number']]
            if digest(current['body'])==known.get('body_sha256'):continue
            saved_issues,saved_attachments=state['issues'],state['attachments']
            state['issues']={k:v for k,v in saved_issues.items() if int(k)<n}
            state['attachments']={}
            expected=body(n,False)
            state['issues'],state['attachments']=saved_issues,saved_attachments
            assert digest(expected)==known.get('body_sha256'),('Cannot reconstruct original',n)
            findings.append(dict(local=n,created_at=current['created_at'],updated_at=current['updated_at'],
                original_hash=digest(expected),remote_hash=digest(current['body']),
                difference=''.join(difflib.unified_diff(expected.splitlines(True),current['body'].splitlines(True),n=1))))
        (OUT/'normalization-audit.json').write_text(json.dumps(findings,indent=2)+'\n')
        print(json.dumps(findings,indent=2),flush=True)
        return
    if args.publish:
        state['phase']='creating';save(state)
        for n in sorted(items):
            if str(n) in state['issues']:continue
            text=body(n,False)
            result=api('POST',f'repos/{REPO}/issues',dict(title=proposals[n]['title'],body=text))
            state['issues'][str(n)]=dict(number=result['number'],url=result['html_url'],phase='created',body_sha256=digest(text))
            save(state)
            print(f'Created {n}/92: {result["html_url"]}',flush=True)
            time.sleep(2)
        state['phase']='attachments';save(state)
        for d in docs.values():
            if not d['parent']:continue
            parent=source_to_local[d['parent']];remote=state['issues'][str(parent)]['number']
            marker=f'<!-- okapi-history-attachment:{d["id"]} -->'
            matches=[c for c in pages(f'repos/{REPO}/issues/{remote}/comments?per_page=100') if marker in c['body']]
            assert len(matches)<=1
            text=attachment_body(d,True)
            if matches:
                result=matches[0]
                # Keep recovered comment content; verification below detects mismatch.
            else:
                result=api('POST',f'repos/{REPO}/issues/{remote}/comments',dict(body=text));time.sleep(2)
            state['attachments'][d['id']]=dict(id=result['id'],url=result['html_url'],parent_local=parent,body_sha256=digest(result['body']))
            save(state)
            print(f'Attached {d["id"]}',flush=True)
        state['phase']='finalizing';save(state)
        for n in sorted(items):
            known=state['issues'][str(n)];text=body(n,True)
            payload=dict(title=proposals[n]['title'],body=text,state=proposals[n]['state'])
            if payload['state']=='closed':payload['state_reason']='not_planned' if n in (5,15,83) else 'completed'
            current=api('GET',f'repos/{REPO}/issues/{known["number"]}')
            assert issue_markers[n] in current['body']
            old_hash=known.get('body_sha256')
            if old_hash and digest(current['body']) not in (old_hash,digest(text)):
                raise RuntimeError(f'Issue {n} body changed externally; reconcile before updating')
            if current['title']!=payload['title'] or current['body']!=text or current['state']!=payload['state']:
                api('PATCH',f'repos/{REPO}/issues/{known["number"]}',payload);time.sleep(2)
            known.update(phase='finalized',body_sha256=digest(text),state=payload['state'],title=payload['title'])
            (PREPARED/f'{n:02d}.md').write_text(text)
            save(state)
            print(f'Finalized {n}/92: {payload["state"]}',flush=True)
    # Read back every issue; title/state/body equality includes all relationships and commit URLs.
    final=pages(f'repos/{REPO}/issues?state=all&per_page=100')
    remote_by_num={i['number']:i for i in final if 'pull_request' not in i}
    assert len(state['issues'])==92 and len(state['attachments'])==4
    for n in sorted(items):
        known=state['issues'][str(n)];actual=remote_by_num[known['number']]
        assert actual['title']==proposals[n]['title'],('title',n)
        assert actual['state']==proposals[n]['state'],('state',n)
        assert actual['body']==body(n,True),('body',n)
        known.update(phase='verified',body_sha256=digest(actual['body']),state=actual['state'],title=actual['title'])
    for d in docs.values():
        if not d['parent']:continue
        record=state['attachments'][d['id']]
        actual=api('GET',f'repos/{REPO}/issues/comments/{record["id"]}')
        assert digest(actual['body'])==record['body_sha256'],('attachment changed',d['id'])
    state['phase']='verified';state['verified_at']=time.strftime('%Y-%m-%dT%H:%M:%SZ',time.gmtime());save(state)
    rows=['# Published Okapi history issues','',f'Verified {state["verified_at"]}: 92 issues, 27 open and 65 closed; four attachment comments.','',
          '| Local | GitHub | Title | State |','| --- | --- | --- | --- |']
    for n in sorted(items):
        remote=state['issues'][str(n)]
        rows.append(f'| {n} | [#{remote["number"]}]({remote["url"]}) | {proposals[n]["title"]} | {proposals[n]["state"]} |')
    (OUT/'published.md').write_text('\n'.join(rows)+'\n')
    print('VERIFIED: 92 issues; 27 open; 65 closed; four attachments; exact bodies, issue links and commit URLs read back.',flush=True)

if __name__=='__main__':
    main()
