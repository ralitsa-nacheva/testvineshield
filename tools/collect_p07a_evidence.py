#!/usr/bin/env python3
"""Read bounded JUnit reports and reviewed source hashes. Never runs Gradle/ADB or reads app data."""
from pathlib import Path
from datetime import datetime, timezone
import argparse
import hashlib
import json
import os
import re
import xml.etree.ElementTree as ET

MAX_REPORT=8*1024*1024
MAX_TOTAL=128*1024*1024
MAX_FILES=2048
MAX_CASES=100000
ROOTS={'host':'shared/build/test-results/testAndroidHostTest',
       'device':'shared/build/outputs/androidTest-results/connected'}

def sha(data): return hashlib.sha256(data).hexdigest()
def manifest_digest(manifest):return sha(json.dumps(manifest,sort_keys=True,separators=(',',':'),ensure_ascii=True).encode('utf-8'))
def tag(node): return node.tag.rsplit('}',1)[-1]
def under(path,root):
    try: path.relative_to(root);return True
    except ValueError:return False

def normalized_source(path):
    if path.is_symlink() or path.stat().st_size>MAX_REPORT:raise ValueError('unsafe_source')
    return path.read_text(encoding='utf-8-sig').replace('\r\n','\n').encode('utf-8')

def parse_report(data,required):
    """Export only allowlisted class/method IDs and status counts, never XML messages/output."""
    text=data.decode('utf-8-sig',errors='strict')
    if '<!DOCTYPE' in text.upper() or '<!ENTITY' in text.upper():raise ValueError('DTD_not_supported')
    root=ET.fromstring(text)
    if tag(root) not in ('testsuite','testsuites'):raise ValueError('not_JUnit')
    rows=[];counts={'passed':0,'failed':0,'skipped':0};suite_problem=False
    def visit(suite):
        nonlocal suite_problem
        children=[c for c in suite if tag(c)=='testcase']
        nested=[c for c in suite if tag(c) in ('testsuite','testsuites')]
        if tag(suite) in ('testsuite','testsuites'):
            for key in ('failures','errors','skipped'):
                value=suite.attrib.get(key,'0')
                if not value.isdecimal():raise ValueError('bad_counter')
                suite_problem |= int(value)>0
            if tag(suite)=='testsuite' and not nested and 'tests' in suite.attrib:
                value=suite.attrib['tests']
                if not value.isdecimal() or int(value)!=len(children):raise ValueError('incomplete_suite')
        for case in children:
            if sum(counts.values())>=MAX_CASES:raise ValueError('too_many_cases')
            kinds={tag(c) for c in case}
            if kinds & {'failure','error','flakyFailure','flakyError','rerunFailure','rerunError'}:state='failed'
            elif 'skipped' in kinds or case.attrib.get('status') in ('notrun','disabled','skipped'):state='skipped'
            else:state='passed'
            counts[state]+=1
            cls=case.attrib.get('classname',suite.attrib.get('name',''))
            # Runner/device/parameter suffixes are deliberately not exported.
            method=case.attrib.get('name','').split('[',1)[0]
            if cls in required and method in required[cls]:rows.append((cls,method,state))
        for item in nested:visit(item)
    visit(root)
    return rows,counts,suite_problem

def discover(root,allowed):
    if allowed.is_symlink():raise ValueError('symlink_build_root')
    if not under(root.resolve(),allowed.resolve()):raise ValueError('reports_outside_shared_build')
    files=[]
    if not root.exists():return files
    if root.is_symlink():raise ValueError('symlink_report_root')
    for directory,dirs,names in os.walk(root,followlinks=False):
        dirs[:]=sorted(d for d in dirs if not (Path(directory)/d).is_symlink())
        for name in sorted(names):
            if name.startswith('TEST-') and name.endswith('.xml'):
                p=Path(directory)/name
                if p.is_symlink() or not p.is_file():raise ValueError('unsafe_report')
                if not under(p.resolve(),allowed.resolve()):raise ValueError('unsafe_report')
                files.append(p)
                if len(files)>MAX_FILES:raise ValueError('too_many_reports')
    return files

def collect(repo,manifest,roots=None):
    repo=repo.resolve();sources=[];newest_source=0;newest_path=None
    for rel,expected in manifest['sources'].items():
        p=repo/rel
        if not under(p.resolve(),repo):raise ValueError('unsafe_source_path')
        try:
            actual=sha(normalized_source(p))
            stamp=p.stat().st_mtime_ns
            if stamp>newest_source:newest_source=stamp;newest_path=rel
            status='matched' if (actual in expected if isinstance(expected,list) else actual==expected) else 'changed'
        except (OSError,ValueError,UnicodeError):actual=None;status='unavailable'
        sources.append({'path':rel,'status':status,'sha256':actual})
    groups={};total_bytes=0
    for kind,required in manifest['required'].items():
        root=Path((roots or {}).get(kind,repo/ROOTS[kind]))
        if not root.is_absolute():root=repo/root
        observed={};counts={'passed':0,'failed':0,'skipped':0};records=[];problems=[];suite_problem=False;old=False
        try:files=discover(root,repo/'shared/build')
        except (OSError,ValueError):files=[];problems.append('report_discovery_failed')
        for index,p in enumerate(files):
            try:
                size=p.stat().st_size
                if size>MAX_REPORT or total_bytes+size>MAX_TOTAL:raise ValueError('report_size_limit')
                with p.open('rb') as stream:data=stream.read(MAX_REPORT+1)
                total_bytes+=len(data)
                if len(data)>MAX_REPORT:raise ValueError('report_size_limit')
                rows,stats,bad=parse_report(data,required);suite_problem|=bad
                stale=p.stat().st_mtime_ns+2_000_000_000<newest_source
                old|=stale
                records.append({'index':index,'sha256':sha(data),'bytes':len(data),
                    'mtime_utc':datetime.fromtimestamp(p.stat().st_mtime,timezone.utc).isoformat(),
                    'older_than_reviewed_sources':stale})
                for key in counts:counts[key]+=stats[key]
                for cls,method,state in rows:observed.setdefault((cls,method),[]).append(state)
            except (OSError,ValueError,UnicodeError,ET.ParseError,RecursionError):problems.append('report_parse_or_bounds_failed')
        methods=[]
        for cls,names in sorted(required.items()):
            for method in names:
                values=observed.get((cls,method),[])
                state='missing' if not values else ('failed' if 'failed' in values else ('skipped' if 'skipped' in values else 'observed_pass'))
                methods.append({'class':cls,'method':method,'status':state,'observations':len(values)})
        complete=bool(methods) and all(x['status']=='observed_pass' for x in methods)
        status='observed_pass' if complete and not problems and not suite_problem and counts['failed']==0 and counts['skipped']==0 else 'incomplete_or_failed'
        groups[kind]={'status':status,'counts_all_reported_cases':counts,'required_methods':methods,
            'reports':records,'problem_codes':sorted(set(problems)),
            'older_report_present':old,'execution_freshness':'mtime_only_not_execution_attestation'}
    source_match=bool(sources) and all(x['status']=='matched' for x in sources)
    ready=source_match and all(g['status']=='observed_pass' and not g['older_report_present'] for g in groups.values())
    return {'schema':1,'stage':'P07A','baseline':manifest['baseline'],
        'collected_at_utc':datetime.now(timezone.utc).isoformat(),
        'newest_reviewed_source':None if newest_path is None else {'path':newest_path,'mtime_utc':datetime.fromtimestamp(newest_source/1_000_000_000,timezone.utc).isoformat()},
        'reviewed_source_comparison':sources,'report_groups':groups,'reports_ready_for_review':ready,
        'release_acceptance':'not_determined','installed_binary_provenance':'not_collected',
        'manual_iOS_fault_16KiB_acceptance':'not_inferred',
        'limits':['No Gradle/ADB execution; reports may be partial, stale or from another installed binary.',
                  'Matching source hashes and mtimes do not attest execution or installed APK identity.',
                  'No physical power-loss/low-space/manual/iOS outcome is inferred.']}

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo',type=Path,default=Path(__file__).resolve().parents[1])
    parser.add_argument('--output',type=Path,required=True)
    parser.add_argument('--host-report-dir',type=Path)
    parser.add_argument('--device-report-dir',type=Path)
    args=parser.parse_args()
    manifest_path=Path(__file__).with_name('p07a_expectations.json')
    manifest=json.loads(manifest_path.read_text(encoding='utf-8'))
    if manifest.get('schema')!=1 or set(manifest.get('required',{}))!=set(ROOTS):parser.error('Unsupported expectation manifest.')
    roots={k:v for k,v in [('host',args.host_report_dir),('device',args.device_report_dir)] if v is not None}
    result=collect(args.repo,manifest,roots)
    result['expectation_manifest_sha256']=sha(manifest_path.read_bytes())
    result['expectation_manifest_content_sha256']=manifest_digest(manifest)
    target=args.output.absolute()
    if target.exists() or target.is_symlink():parser.error('Output exists; choose a fresh JSON filename.')
    # Never place exports among app source or version-control internals.
    repo=args.repo.resolve()
    if under(target.resolve(),repo/'shared/src') or under(target.resolve(),repo/'.git'):parser.error('Unsafe output location.')
    target.parent.mkdir(parents=True,exist_ok=True)
    with target.open('x',encoding='utf-8') as stream:json.dump(result,stream,indent=2);stream.write('\n')
    print('Evidence JSON written. Reports ready for review:',result['reports_ready_for_review'])
    for kind,group in result['report_groups'].items():
        missing=sum(x['status']=='missing' for x in group['required_methods'])
        print(kind,group['status'],'missing required methods:',missing,'older report present:',group['older_report_present'])
    print('Reviewed source mismatches:',sum(x['status']!='matched' for x in result['reviewed_source_comparison']))
    print('Exit2 means evidence needs review; it does not by itself mean the app tests failed.')
    print('This does not mark P06/P07 or a platform release accepted.')
    return 0 if result['reports_ready_for_review'] else 2
if __name__=='__main__':raise SystemExit(main())
