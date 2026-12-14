#!/usr/bin/env python3
"""Synthetic report/parser tests only; never execute Gradle/ADB or access app data."""
from pathlib import Path
from tempfile import TemporaryDirectory
import hashlib
import json
import os
import subprocess
import sys
import unittest
import importlib.util

# Isolated/embedded Python can exclude the script directory from sys.path.
# Load this exact sibling, never an unrelated installed package or cwd module.
_collector_path=Path(__file__).resolve().with_name('collect_p07a_evidence.py')
if not _collector_path.is_file():
    raise SystemExit('Missing sibling collect_p07a_evidence.py. Put all three P07A tool files together in the project tools folder.')
_spec=importlib.util.spec_from_file_location('vineshield_p07a_collector',_collector_path)
if _spec is None or _spec.loader is None:
    raise SystemExit('Unable to load the sibling P07A collector.')
c=importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(c)

CLS='com.rncoding.testvineshield.Check'
REQ={CLS:['known']}
def xml(body='',attrs='tests="1" failures="0" errors="0"',name='known',cls=CLS):
    return f'<testsuite {attrs}><testcase classname="{cls}" name="{name}">{body}</testcase></testsuite>'.encode()
class CollectorTests(unittest.TestCase):
    def setUp(self):
        self.tmp=TemporaryDirectory();self.addCleanup(self.tmp.cleanup);self.repo=Path(self.tmp.name)
        (self.repo/'shared/src').mkdir(parents=True);self.source=self.repo/'shared/src/Input.kt';self.source.write_text('reviewed\n')
        self.manifest={'baseline':'synthetic','sources':{'shared/src/Input.kt':c.sha(b'reviewed\n')},'required':{'host':REQ,'device':REQ}}
    def write(self,kind,data=None):
        root=self.repo/c.ROOTS[kind];root.mkdir(parents=True,exist_ok=True)
        p=root/'TEST-check.xml';p.write_bytes(data or xml());return p
    def collect(self):return c.collect(self.repo,self.manifest)
    def test_complete_reports_are_observations_not_release_acceptance(self):
        self.write('host');self.write('device');r=self.collect()
        self.assertTrue(r['reports_ready_for_review']);self.assertEqual('not_determined',r['release_acceptance'])
        self.assertEqual('not_inferred',r['manual_iOS_fault_16KiB_acceptance'])
    def test_missing_reports_never_pass(self):
        r=self.collect();self.assertFalse(r['reports_ready_for_review'])
        self.assertEqual('missing',r['report_groups']['host']['required_methods'][0]['status'])
    def test_failure_messages_logs_properties_and_parameter_values_are_not_exported(self):
        data=b'<testsuite tests="1"><properties><property name="password" value="TOP_SECRET"/></properties><testcase classname="'+CLS.encode()+b'" name="known[TOP_SECRET]"><failure message="TOP_SECRET">TOP_SECRET</failure></testcase><system-out>TOP_SECRET</system-out><system-err>TOP_SECRET</system-err></testsuite>'
        self.write('host',data);self.write('device');r=self.collect()
        self.assertNotIn('TOP_SECRET',json.dumps(r));self.assertFalse(r['reports_ready_for_review'])
    def test_skipped_required_case_is_not_passed(self):
        rows,counts,_=c.parse_report(xml('<skipped/>'),REQ)
        self.assertEqual('skipped',rows[0][2]);self.assertEqual(1,counts['skipped'])
    def test_notrun_attribute_is_not_passed(self):
        rows,_,_=c.parse_report(xml().replace(b'name="known"',b'name="known" status="notrun"'),REQ)
        self.assertEqual('skipped',rows[0][2])
    def test_flaky_pass_on_retry_is_not_silently_accepted(self):
        rows,_,_=c.parse_report(xml('<flakyFailure/>'),REQ);self.assertEqual('failed',rows[0][2])
    def test_suite_level_failure_blocks_otherwise_complete_reports(self):
        self.write('host',xml(attrs='tests="1" errors="1"'));self.write('device');self.assertFalse(self.collect()['reports_ready_for_review'])
    def test_unknown_failing_test_blocks_without_exporting_its_name(self):
        data=b'<testsuite tests="2">'+xml().split(b'>',1)[1].rsplit(b'</testsuite>',1)[0]+b'<testcase classname="PRIVATE_CLASS" name="PRIVATE_NAME"><failure/></testcase></testsuite>'
        self.write('host',data);self.write('device');r=self.collect()
        self.assertFalse(r['reports_ready_for_review']);self.assertNotIn('PRIVATE_NAME',json.dumps(r));self.assertNotIn('PRIVATE_CLASS',json.dumps(r))
    def test_empty_incomplete_suite_is_rejected(self):
        with self.assertRaises(ValueError):c.parse_report(b'<testsuite tests="4"/>',REQ)
    def test_DTD_and_entities_are_rejected(self):
        with self.assertRaises(ValueError):c.parse_report(b'<!DOCTYPE testsuite [<!ENTITY x "secret">]><testsuite/>',REQ)
    def test_non_utf8_reports_are_rejected(self):
        with self.assertRaises(UnicodeError):c.parse_report('<testsuite/>'.encode('utf-16'),REQ)
    def test_oversize_report_is_reported_without_reading_contents(self):
        self.write('host',b'x'*(c.MAX_REPORT+1));self.write('device');r=self.collect()
        self.assertFalse(r['reports_ready_for_review']);self.assertIn('report_parse_or_bounds_failed',r['report_groups']['host']['problem_codes'])
    def test_stale_report_does_not_count_as_current_evidence(self):
        p=self.write('host');self.write('device');os.utime(p,(1,1));r=self.collect()
        self.assertTrue(r['report_groups']['host']['older_report_present']);self.assertFalse(r['reports_ready_for_review'])
    def test_changed_reviewed_source_is_visible(self):
        self.source.write_text('changed\n');self.write('host');self.write('device');r=self.collect()
        self.assertEqual('changed',r['reviewed_source_comparison'][0]['status']);self.assertFalse(r['reports_ready_for_review'])
    def test_CRLF_sources_match_reviewed_LF_hashes(self):
        self.source.write_bytes(b'reviewed\r\n');self.write('host');self.write('device');self.assertTrue(self.collect()['reports_ready_for_review'])
    def test_report_roots_outside_shared_build_are_rejected(self):
        with self.assertRaises(ValueError):c.discover(self.repo/'private',self.repo/'shared/build')
    def test_symbolic_report_file_is_not_followed(self):
        root=self.repo/c.ROOTS['host'];root.mkdir(parents=True)
        try:(root/'TEST-link.xml').symlink_to(self.source)
        except (OSError,NotImplementedError):self.skipTest('Host cannot create test symlinks')
        self.assertFalse(self.collect()['reports_ready_for_review'])
    def test_duplicate_failure_cannot_be_hidden_by_a_pass(self):
        p=self.write('host');(p.parent/'TEST-other.xml').write_bytes(xml('<failure/>'));self.write('device')
        r=self.collect();self.assertEqual('failed',r['report_groups']['host']['required_methods'][0]['status'])
    def test_reviewed_secondary_hash_is_accepted_without_rewriting_source(self):
        data=b'reviewed import cleanup\n';self.source.write_bytes(data)
        self.manifest['sources']['shared/src/Input.kt']=[c.sha(b'reviewed\n'),c.sha(data)]
        self.write('host');self.write('device');self.assertTrue(self.collect()['reports_ready_for_review'])
        self.assertEqual(data,self.source.read_bytes())
    def test_CLI_refuses_to_replace_existing_output(self):
        target=self.repo/'existing.json';target.write_text('PRESERVE')
        result=subprocess.run([sys.executable,str(Path(c.__file__).resolve()),'--repo',str(self.repo),'--output',str(target)],capture_output=True,text=True)
        self.assertEqual(2,result.returncode);self.assertEqual('PRESERVE',target.read_text())
    def test_CLI_missing_reports_exports_gaps_without_absolute_workspace_path(self):
        target=self.repo/'new.json'
        result=subprocess.run([sys.executable,str(Path(c.__file__).resolve()),'--repo',str(self.repo),'--output',str(target)],capture_output=True,text=True)
        self.assertEqual(2,result.returncode);text=target.read_text();data=json.loads(text)
        self.assertFalse(data['reports_ready_for_review']);self.assertNotIn(str(self.repo),text)
        self.assertEqual('not_determined',data['release_acceptance'])
    def test_isolated_python_can_load_exact_sibling_without_sys_path_changes(self):
        result=subprocess.run([sys.executable,'-I',str(Path(__file__).resolve()),'CollectorTests.test_missing_reports_never_pass'],capture_output=True,text=True)
        self.assertEqual(0,result.returncode,result.stdout+result.stderr)
    def test_missing_sibling_has_actionable_error(self):
        script=self.repo/'verify_p07a_collector.py';script.write_bytes(Path(__file__).read_bytes())
        result=subprocess.run([sys.executable,'-I',str(script)],capture_output=True,text=True)
        self.assertNotEqual(0,result.returncode);self.assertIn('Missing sibling collect_p07a_evidence.py',result.stdout+result.stderr)
        self.assertNotIn('Traceback',result.stdout+result.stderr)
    def test_manifest_content_digest_ignores_only_JSON_representation(self):
        value={'baseline':'synthetic','required':{'a':['b']}}
        lf=json.dumps(value,indent=2)+'\n';crlf=lf.replace('\n','\r\n')
        self.assertEqual(c.manifest_digest(json.loads(lf)),c.manifest_digest(json.loads(crlf)))
        changed={'baseline':'synthetic','required':{'a':['other']}}
        self.assertNotEqual(c.manifest_digest(value),c.manifest_digest(changed))
    def test_namespace_reports_are_supported(self):
        rows,_,_=c.parse_report(xml().replace(b'<testsuite ',b'<testsuite xmlns="urn:test" '),REQ);self.assertEqual('passed',rows[0][2])
if __name__=='__main__':unittest.main(verbosity=2)
