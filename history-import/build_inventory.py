#!/usr/bin/env python3
"""Render the reviewed, pinned history import. No GitHub writes or live Git reads.

The original inventory is immutable in inventory-snapshot.json. New commits require
an explicit snapshot update and editorial assignments, never keyword fallback.
"""
import collections
import hashlib
import json
import re
from pathlib import Path

OUT = Path(__file__).resolve().parent
ROOT = OUT.parent

def read(name):
    return json.loads((OUT / name).read_text())

def write(name, text):
    (OUT / name).write_text(text.rstrip() + '\n')

def dump(name, obj):
    write(name, json.dumps(obj, indent=2))

def main():
    original = read('inventory-snapshot.json')
    assignments = read('assignments.json')
    additions = read('new-work-items.json')
    proposals = read('proposal.json')
    proposed = {p['number']: p for p in proposals}
    assert len(proposed) == len(proposals) == 92
    aliases = read('aliases.json')['renamed_sources']
    by_sha = {c['sha']: c for c in original['commits']}
    assert len(by_sha) == len(original['commits'])
    assert len({a['sha'] for a in assignments}) == len(assignments)
    assert {a['sha'] for a in assignments} == set(by_sha), 'Missing or duplicate editorial decisions'
    by_source = {}
    work_items = {}
    for d in original['documents']:
        if d['role'] == 'attachment':
            continue
        source = aliases.get(d['id'], d['id'])
        n = int(Path(source).name.split('-')[0])
        assert n not in work_items
        by_source[d['id']] = n
        work_items[n] = dict(number=n, id=d['id'], title=re.sub(r'^\d+\.', str(n)+'.', d['title']), source=source,
            original_source=d['id'], original_source_state=d['source_state'],
            source_sha256_at_snapshot=d['sha256'], plan_rows_at_snapshot=d['plan_rows'],
            disposition='Preserve source disposition; assignment alone does not close work',
            github_number=None, publication_state='local-review', commits=[], references=[])
    for item in additions:
        n = item['number']
        assert n not in work_items
        work_items[n] = dict(item, github_number=None, publication_state='local-review', commits=[], references=[])
    assert sorted(work_items) == list(range(1, 93)), 'Canonical numbering must be unique and contiguous'
    for n, item in work_items.items():
        proposal = proposed[n]
        assert proposal['state'] in ('open', 'closed')
        item.update(title=proposal['title'], state=proposal['state'], status_reason=proposal['reason'],
                    review_kind=proposal['kind'], factory_ready=False)
        item['disposition'] = proposal['state'].capitalize() + ' — ' + proposal['reason']
    commits = []
    for decision in assignments:
        c = by_sha[decision['sha']]
        n = decision['issue']
        assert n in work_items
        secondary = sorted({by_source[s] for s in decision['documentary_links']} - {n})
        # Preserve numeric-reference resolution independently of editorial primary ownership.
        resolved_refs = [dict(original=a['reference'], issue=26,
            reason='Commit discusses kmp-jwt/Jwks and predates the distinct revalidation design.')
            for a in c['ambiguous_references']]
        record = {k: c[k] for k in ['sha','in_head','authored_at','committed_at','subject','body','paths']}
        record.update(primary_issue=n, documentary_references=secondary,
            mapping_status='assigned', decision=decision['reason'],
            evidence_paths=c['paths'], resolved_numeric_references=resolved_refs,
            evidence_limit='Historical association reviewed from commit metadata and paths; not a new verification of behavior.')
        commits.append(record)
        work_items[n]['commits'].append(c['sha'])
        for related in secondary:
            work_items[related]['references'].append(c['sha'])
    by_sha = {c['sha']: c for c in commits}
    for item in work_items.values():
        if 'source' in item:
            assert (ROOT / item['source']).exists(), item['source']
        item['main_commits'] = sum(by_sha[s]['in_head'] for s in item['commits'])
        item['other_ref_commits'] = len(item['commits']) - item['main_commits']
    counts = dict(source_documents=len(original['documents']), existing_work_items=71,
        new_work_items=len(additions), work_items=len(work_items), commits=len(commits),
        main_commits=sum(c['in_head'] for c in commits), other_ref_commits=sum(not c['in_head'] for c in commits),
        assigned=len(commits), tentative=0, unassigned=0, unresolved_numeric_references=0,
        open_issues=sum(p['state']=='open' for p in proposals),
        closed_issues=sum(p['state']=='closed' for p in proposals))
    dump('manifest.json',dict(schema_version=2, snapshot={k:v for k,v in original['snapshot'].items() if k != 'counts'}, resolution_counts=counts,
        numbering_aliases=aliases, work_items=list(work_items.values()), commits=commits))
    # Flat full coverage, with precise ownership rather than a list of guesses.
    lines=['# Reviewed commit mapping', '',
        'Every captured commit has one primary historical work item. Additional document references are retained separately; they do not imply implementation or completion.', '',
        f"Pinned main: `{original['snapshot']['head']}`. All {len(commits)} commits assigned; no tentative or unassigned entries.", '',
        '| Commit | Location | Subject | Primary issue | Other documentary references |',
        '| --- | --- | --- | --- | --- |']
    for c in commits:
        lines.append(f"| `{c['sha'][:10]}` | {'main' if c['in_head'] else 'other ref'} | {c['subject'].replace('|','/')} | [local {c['primary_issue']}](issues.md#local-{c['primary_issue']}) | {', '.join(map(str,c['documentary_references'])) or '—'} |")
    write('commits.md','\n'.join(lines))
    lines=['# Issue inventory and commit evidence', '',
        'Canonical local numbers 1–92 identify work items, not GitHub issue numbers. Source paths and original import markers remain traceable through aliases.json. A source change may only record a decision.', '',
        '| Local issue | Work item | Main commits | Other refs |', '| --- | --- | ---: | ---: |']
    for n,item in sorted(work_items.items()):
        title=item['title'].replace('|','/')
        lines.append(f"| [{n}](#local-{n}) | {title} | {item['main_commits']} | {item['other_ref_commits']} |")
    for n,item in sorted(work_items.items()):
        lines.extend(['',f'<a id="local-{n}"></a>',f'## Local {n}: {item["title"]}', ''])
        if 'source' in item:
            lines.append(f"Source: [{item['source']}](../{item['source']}). At snapshot: {item['original_source_state']}.")
            if item['source'] != item['original_source']:
                lines.append(f"Historical alias: `{item['original_source']}`. Its old number must not be used as the current identity.")
        else:
            lines += [f"Draft: [{item['title']}]({item['draft']}).", '',item['disposition']]
        lines += ['', 'Primary historical commits:', '']
        lines += [f"- `{s[:10]}` {by_sha[s]['subject']} ({'main' if by_sha[s]['in_head'] else 'other ref only'})" for s in item['commits']]
        if not item['commits']:
            lines.append('No primary implementation/history commit assigned. This may be an open plan or a document created by a broader planning commit; do not infer completion.')
        if item['references']:
            lines += ['', 'Other commits referencing or editing this document: '+', '.join('`'+s[:10]+'`' for s in item['references'])+'.']
    write('issues.md','\n'.join(lines))
    # Draft bodies are generated from curated scopes plus exact recorded chronology.
    for item in additions:
        n=item['number']; assigned=[by_sha[s] for s in work_items[n]['commits']]
        marker='experiment/night-tide-e2-interpreters' if n==85 else item['id']
        lines=[f'<!-- okapi-history-import:{marker} -->',f'# [History / local {n}] {item["title"]}', '',
            '> Retrospective, reconstructed from repository documents and Git history.',
            f'> Proposed disposition: **{item["disposition"]}**. Local draft; nothing published.', '',
            '## Scope and outcome', '', item['scope'], '', '## Historical evidence', '']
        for c in assigned:
            lines.append(f"- [{c['sha'][:7]}](https://github.com/nomisRev/Okapi/commit/{c['sha']}) — {c['subject']} ({c['authored_at'][:10]}; {'on snapshot main' if c['in_head'] else 'only on another captured ref'}).")
        paths=collections.Counter(p for c in assigned for p in c['paths'])
        # A few concrete entry points, not a bulk dump of changed paths or commit bodies.
        entries=[p for p in paths if p.endswith('README.md') or p.endswith('ISSUE.md')]
        if n==90:
            entries=['upstream-issues/']
        if not entries:
            entries=list(paths)[:5]
        lines += ['', 'Evidence entry points: '+', '.join('`'+p+'`' for p in entries[:6])+'.', '',
            '## Related work', '',
            ', '.join(f'Local issue {r}' for r in item['related'])+'.' if item['related'] else 'Standalone historical work item.', '',
            '## Verification and publication boundary', '',
            'Commit messages and versioned documents are historical evidence. No historical CI logs were recovered and no application tests were rerun during the import. Assigning this history does not newly certify its correctness or close related plans.', '',
            'Proposed commit links require publishing the local code history: the observed Okapi remote main contains only an unrelated README root. Branch-only changes must not be described as shipped on main.', '',
            f"Snapshot: `{original['snapshot']['head']}`. The full commit-to-issue mapping is preserved locally in `history-import/manifest.json`."]
        write(item['draft'],'\n'.join(lines))
    lines=['# Missing historical issues — drafted', '',
        'These 21 local issue drafts replace the earlier ten suggested groupings. Each has a bounded scope, disposition, chronology and relationships. All commit assignments are resolved locally; publication still requires review.', '',
        '| Local | Draft | Disposition | Primary commits |', '| --- | --- | --- | ---: |']
    for item in additions:
        lines.append(f"| {item['number']} | [{item['title']}]({item['draft']}) | {item['disposition']} | {len(work_items[item['number']]['commits'])} |")
    write('proposed-work-items.md','\n'.join(lines))
    lines=['# Resolved gaps and remaining publication boundaries', '',
        '## Mapping is complete for the captured snapshot', '',
        f"All {len(commits)} commits have explicit historical assignments. No tentative matches, unassigned commits or unresolved numeric references remain. No current code behavior was inferred solely from an issue closure.", '',
        '## Numbering corrections', '',
        '- JWT retains 26; HTTP revalidation is 70. All ambiguous numeric 26 references in captured commit messages describe JWT work; the revalidation-specific commits map to 70 or the cache work in 65.',
        '- Client caching retains 65; the uncommitted conditional-responses plan is 71.',
        '- The original HTTP/2 reference to 22 in c6570b4 is assigned to 23, following fd55843. Cloudflare retains 22.',
        '- Reviews and .diff files remain attachments to 15, 22, 26 and 35. They are not duplicate work items.',
        '- Missing historical items use local numbers 72–92. These are review-package numbers, not reserved GitHub numbers.', '',
        '## Uncommitted sources at capture', '']
    for d in original['documents']:
        if d['source_state']!='committed':
            lines.append(f"- `{aliases.get(d['id'],d['id'])}`: {d['source_state']}.")
    lines += ['', 'The renaming edits made for this import are additional uncommitted changes. Source text captured before those edits is preserved in inventory-snapshot.json.', '',
        '## Work absent from snapshot main', '']
    for c in commits:
        if not c['in_head']:
            lines.append(f"- `{c['sha'][:10]}` → local {c['primary_issue']}: {c['subject']}.")
    lines += ['', '## Publication and evidence boundaries', '',
        '- No GitHub issues were created and no branch was pushed.',
        '- The SSH observation found only remote main at f236909c1fcd28895219e814981ec87186160c8a, with no common ancestor with local main. Code-history publication remains separate.',
        '- Original issue texts, messages, hashes and candidate suggestions are retained in the immutable inventory-snapshot.json for audit. Its old candidate labels are superseded by assignments.json and the rendered manifest.',
        '- This import covers the captured refs, not later concurrent commits, reflog-only objects or unknown remote-only history.',
        '- Work before the initial repository import cannot be recovered at commit granularity.',
        '- Historical test statements remain documentary claims. Current implementation status and open-plan acceptance still require their normal verification.',
        '- Review the local issue bodies and dispositions before publication; remap local links to actual GitHub numbers and reconcile stable markers again.']
    write('gaps.md','\n'.join(lines))
    lines=['# Mapping decisions', '',
        'Editorial assignments are explicit per commit in assignments.json. The frozen first-pass suggestions are evidence of the import process, not pending work. The table shows every formerly tentative/unassigned commit and any corrected direct association.', '',
        '| Commit | Previous classification | Assigned issue | Basis |', '| --- | --- | --- | --- |']
    for decision in assignments:
        old=next(c for c in original['commits'] if c['sha']==decision['sha'])
        if old['coverage']!='evidence-linked' or decision['reason'].startswith('Editorial'):
            n=decision['issue'];item=work_items[n]
            evidence=', '.join('`'+p+'`' for p in old['paths'][:3]) or 'Merge commit; branch integration event.'
            lines.append(f"| `{old['sha'][:10]}` | {old['coverage']} | [local {n}](issues.md#local-{n}) | {old['subject'].replace('|','/')} — {evidence.replace('|','/')} |")
    lines += ['', '## Explicit number-reference resolutions', '']
    for c in commits:
        for ref in c['resolved_numeric_references']:
            lines.append(f"- `{c['sha'][:10]}`: `{ref['original'].replace(chr(10),' ')}` → local {ref['issue']}; {ref['reason']}")
    write('mapping-decisions.md','\n'.join(lines))
    lines=['# Final issue titles and proposed states', '',
        f"**{counts['open_issues']} open; {counts['closed_issues']} closed.** All states are proposals for review. Numbers are local IDs, not GitHub issue numbers.", '',
        'A closed research, reversal or accepted-decision record does not claim production delivery. Open means unfinished or awaiting a decision; no imported issue is automatically ready for an agent.', '',
        'Independent review: [review report](independent-review.md). [Response and changes](review-response.md).', '',
        '| Local | Final title | State | Reason |', '| --- | --- | --- | --- |']
    for proposal in sorted(proposals, key=lambda p:p['number']):
        n=proposal['number']
        lines.append(f"| {n} | [{proposal['title']}](issues.md#local-{n}) | {proposal['state'].capitalize()} | {proposal['reason']} |")
    write('titles-and-states.md','\n'.join(lines))
    print(json.dumps(counts,indent=2))

if __name__ == '__main__':
    main()
