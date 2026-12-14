#!/usr/bin/env python3
"""Synthetic adversarial APK/ELF tests; does not execute native code or attest a device."""
from pathlib import Path
import importlib.util,struct,sys,subprocess,tempfile,unittest,zipfile,warnings,json
from unittest.mock import patch
p=Path(__file__).with_name('inspect_p07d_apk.py')
if not p.is_file():raise SystemExit('Missing sibling inspect_p07d_apk.py; keep both P07D tools together.')
spec=importlib.util.spec_from_file_location('p07d_apk',p);m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m)
def load(align=16384,off=0,addr=0,files=512,mem=512,flags=5):return (1,flags,off,addr,0,files,mem,align)
def relro(addr=0x5000,mem=0x300):return (0x6474e552,4,0x1000,addr,0,0x100,mem,1)
def binary(bits=2,machine=None,segments=None):
 machine=(183 if bits==2 else 40) if machine is None else machine
 segments=segments or [load()];ident=b'\x7fELF'+bytes([bits,1,1])+bytes(9);header=64 if bits==2 else 52;ps=56 if bits==2 else 32
 fmt='<16sHHIQQQIHHHHHH' if bits==2 else '<16sHHIIIIIHHHHHH'
 data=bytearray(8192);struct.pack_into(fmt,data,0,ident,3,machine,1,0,header,0,0,header,ps,len(segments),0,0,0)
 for i,x in enumerate(segments):
  if bits==2:struct.pack_into('<IIQQQQQQ',data,header+i*ps,*x)
  else:
   kind,flags,off,addr,phys,files,mem,align=x;struct.pack_into('<IIIIIIII',data,header+i*ps,kind,off,addr,phys,files,mem,flags,align)
 return bytes(data)
def apk(path,data=None,aligned=True,compressed=False,manifest=True,name='lib/arm64-v8a/libsealite_jni.so',extra_entries=()):
 with zipfile.ZipFile(path,'w') as z:
  info=zipfile.ZipInfo(name);info.compress_type=zipfile.ZIP_DEFLATED if compressed else zipfile.ZIP_STORED
  if aligned:
   count=(-30-len(name.encode()))%16384
   if count<4:count+=16384
   info.extra=struct.pack('<HH',0xcafe,count-4)+bytes(count-4)
  z.writestr(info,binary() if data is None else data)
  if manifest:z.writestr('AndroidManifest.xml',b'synthetic; manifest is deliberately not parsed')
  for n,b in extra_entries:z.writestr(n,b)
 return path
fixture=Path(__file__).parent/'fixtures/p07d1_reported_relro_headers.json'
if not fixture.is_file():raise SystemExit('Missing fixtures/p07d1_reported_relro_headers.json; copy all P07D1 changes/tools files preserving folders.')
FACTS=json.loads(fixture.read_text(encoding='utf-8'))['libraries']
def reported_prefix(row):
    # Only relevant program headers are reconstructed; this is deliberately not the original .so.
    bits=2 if row['elf_bits']==64 else 1;header=64 if bits==2 else 52;ps=56 if bits==2 else 32
    entries=[(1,x) for x in row['load_segments']]+[(0x6474e552,x) for x in row['relro_segments']]
    result=bytearray(min(row['bytes'],m.MAX_HEADER));ident=b'\x7fELF'+bytes([bits,1,1])+bytes(9)
    struct.pack_into('<16sHHIQQQIHHHHHH' if bits==2 else '<16sHHIIIIIHHHHHH',result,0,ident,3,row['machine'],1,0,header,0,0,header,ps,len(entries),0,0,0)
    for i,(kind,x) in enumerate(entries):
        fields=(kind,6 if x['writable'] else 4,x['offset'],x['virtual_address'],0,x['file_bytes'],x['memory_bytes'],x['alignment'])
        if bits==2:struct.pack_into('<IIQQQQQQ',result,header+i*ps,*fields)
        else:
            kind,flags,off,addr,phys,files,mem,align=fields;struct.pack_into('<IIIIIIII',result,header+i*ps,kind,off,addr,phys,files,mem,flags,align)
    return result
class Checks(unittest.TestCase):
 def setUp(self):self.tmp=tempfile.TemporaryDirectory();self.addCleanup(self.tmp.cleanup);self.root=Path(self.tmp.name)
 def inspect(self,**kwargs):return m.inspect_apk(apk(self.root/'input.apk',**kwargs))
 def decode(self,b,abi='arm64-v8a'):return m.elf(b[:m.MAX_HEADER],len(b),abi)
 def test_valid64_stored_aligned_is_static_only(self):
  r=self.inspect();self.assertTrue(r['static_checks_ready_for_review']);self.assertEqual('not_determined',r['runtime_16KiB_acceptance']);self.assertEqual('not_collected',r['installed_binary_provenance'])
 def test_x86_64_is_checked(self):self.assertFalse(self.decode(binary(machine=62),'x86_64')['alignment_problems'])
 def test_valid32_is_parsed(self):self.assertEqual(32,self.decode(binary(bits=1),'armeabi-v7a')['elf_bits'])
 def test_32_only_does_not_establish64_support(self):self.assertIn('no_64bit_native_libraries',self.inspect(data=binary(bits=1),name='lib/armeabi-v7a/libsealite_jni.so')['problem_codes'])
 def test_low_load_alignment_blocks(self):self.assertIn('native_64bit_alignment_problem',self.inspect(data=binary(segments=[load(4096)]))['problem_codes'])
 def test_unaligned_zip_blocks(self):self.assertIn('stored_64bit_ZIP_unaligned',self.inspect(aligned=False)['problem_codes'])
 def test_compressed_lib_requires_manifest_review(self):self.assertIn('compressed_64bit_manifest_review_required',self.inspect(compressed=True)['problem_codes'])
 def test_no_relro_is_informational(self):self.assertEqual([],self.decode(binary())['relro_segments'])
 def test_relro_exact_load_end_is_allowed(self):self.assertFalse(self.decode(binary(segments=[load(),load(off=0x1000,addr=0x5000,files=0x100,mem=0x300,flags=6),relro()]))['alignment_problems'])
 def test_relro_aligned_end_is_allowed(self):self.assertFalse(self.decode(binary(segments=[load(),load(off=0x1000,addr=0x5000,files=0x100,mem=0x4000,flags=6),relro(mem=0x3000)]))['alignment_problems'])
 def test_relro_tail_with_writable_data_blocks(self):self.assertIn('RELRO_trailing_writable_data_in_16KiB_page',self.decode(binary(segments=[load(),load(off=0x1000,addr=0x5000,files=0x100,mem=0x500,flags=6),relro()]))['alignment_problems'])
 def test_uncontained_relro_blocks(self):self.assertIn('RELRO_containment_unverified',self.decode(binary(segments=[load(),relro()]))['alignment_problems'])
 def test_bad_magic_is_not_ready(self):self.assertIn('native_ELF_parse_problem',self.inspect(data=b'not ELF')['problem_codes'])
 def test_truncated_header_is_rejected(self):
  with self.assertRaises(m.Rejected):self.decode(binary()[:30])
 def test_big_endian_is_rejected(self):
  data=bytearray(binary());data[5]=2
  with self.assertRaises(m.Rejected):self.decode(data)
 def test_wrong_abi_is_rejected(self):
  with self.assertRaises(m.Rejected):self.decode(binary(machine=62))
 def test_bad_segment_file_range_is_rejected(self):
  with self.assertRaises(m.Rejected):self.decode(binary(segments=[load(files=9000,mem=9000)]))
 def test_bad_memory_size_is_rejected(self):
  with self.assertRaises(m.Rejected):self.decode(binary(segments=[load(files=512,mem=1)]))
 def test_non_power_of_two_alignment_is_rejected(self):
  with self.assertRaises(m.Rejected):self.decode(binary(segments=[load(align=12000)]))
 def test_incongruent_virtual_offset_is_rejected(self):
  with self.assertRaises(m.Rejected):self.decode(binary(segments=[load(off=1,addr=0)]))
 def test_missing_manifest_is_rejected(self):self.assertIn('APK_manifest_missing',self.inspect(manifest=False)['problem_codes'])
 def test_missing_file_is_safe_failure(self):self.assertFalse(m.inspect_apk(self.root/'missing.apk')['static_checks_ready_for_review'])
 def test_symlink_input_is_rejected(self):
  with patch.object(Path,'is_symlink',return_value=True):self.assertIn('regular_APK_required',self.inspect()['problem_codes'])
 def test_duplicate_entries_are_rejected(self):
  with warnings.catch_warnings():
   warnings.simplefilter('ignore');r=self.inspect(extra_entries=[('AndroidManifest.xml',b'duplicate')])
  self.assertIn('duplicate_ZIP_entry',r['problem_codes'])
 def test_traversal_is_rejected_without_extracting(self):self.assertIn('unsafe_ZIP_path',self.inspect(extra_entries=[('../escape',b'no')])['problem_codes']);self.assertFalse((self.root.parent/'escape').exists())
 def test_native_symlink_is_rejected(self):
  path=apk(self.root/'link.apk')
  with zipfile.ZipFile(path,'a') as z:
   info=zipfile.ZipInfo('lib/arm64-v8a/link.so');info.external_attr=(0o120777<<16);z.writestr(info,binary())
  self.assertIn('native_symlink',m.inspect_apk(path)['problem_codes'])
 def test_size_cap_is_checked_before_hashing(self):
  with patch.object(m,'MAX_APK',10):self.assertIn('APK_size_limit',self.inspect()['problem_codes'])
 def test_library_count_is_bounded(self):
  with patch.object(m,'MAX_LIBS',1):self.assertIn('native_library_count',self.inspect(extra_entries=[('lib/arm64-v8a/other.so',binary())])['problem_codes'])
 def test_corrupted_native_crc_blocks(self):
  path=apk(self.root/'corrupt.apk')
  with zipfile.ZipFile(path) as z,path.open('rb') as f:offset=m.local_data_offset(f,z.getinfo('lib/arm64-v8a/libsealite_jni.so'),path.stat().st_size)
  b=bytearray(path.read_bytes());b[offset+8000]^=1;path.write_bytes(b)
  self.assertIn('APK_read_or_format_error',m.inspect_apk(path)['problem_codes'])
 def test_directory_size_is_bounded_before_zipfile_open(self):
  path=apk(self.root/'directory.apk');data=bytearray(path.read_bytes());i=data.rfind(b'PK\x05\x06');struct.pack_into('<I',data,i+12,9*1024*1024);path.write_bytes(data)
  self.assertIn('ZIP_directory_limit',m.inspect_apk(path)['problem_codes'])
 def test_zip64_directory_is_reported_unsupported(self):
  path=apk(self.root/'zip64.apk');data=bytearray(path.read_bytes());i=data.rfind(b'PK\x05\x06');struct.pack_into('<HH',data,i+8,65535,65535);path.write_bytes(data)
  self.assertIn('ZIP64_directory_unsupported',m.inspect_apk(path)['problem_codes'])
 def test_relro_next_writable_load_in_same_page_blocks(self):
  segments=[load(),load(off=0x1000,addr=0x5000,files=0x100,mem=0x300,flags=6),relro(),load(off=0x1400,addr=0x5400,files=0x100,mem=0x100,flags=6)]
  self.assertIn('RELRO_next_writable_LOAD_shares_trailing_page',self.decode(binary(segments=segments))['alignment_problems'])
 def test_expected_cipher_library_must_be_present(self):
  self.assertIn('Sealite_missing_from_shipped_64bit_ABI',self.inspect(name='lib/arm64-v8a/other.so')['problem_codes'])
 def test_cipher_presence_is_checked_per_shipped64_abi(self):
  self.assertIn('Sealite_missing_from_shipped_64bit_ABI',self.inspect(extra_entries=[('lib/x86_64/other.so',binary(machine=62))])['problem_codes'])
 def test_corrupted_deflate_is_reported_without_traceback(self):
  path=apk(self.root/'deflate.apk',compressed=True)
  with zipfile.ZipFile(path) as z,path.open('rb') as f:offset=m.local_data_offset(f,z.getinfo('lib/arm64-v8a/libsealite_jni.so'),path.stat().st_size)
  b=bytearray(path.read_bytes());b[offset]=0xff;path.write_bytes(b)
  self.assertIn('APK_read_or_format_error',m.inspect_apk(path)['problem_codes'])
 def test_zip64_locator_cannot_bypass_directory_bound(self):
  path=apk(self.root/'locator.apk');data=bytearray(path.read_bytes());i=data.rfind(b'PK\x05\x06')
  data[i:i]=struct.pack('<4sIQI',b'PK\x06\x07',0,0,1);path.write_bytes(data)
  self.assertIn('ZIP64_directory_unsupported',m.inspect_apk(path)['problem_codes'])
 def test_reported_arm64_graphics_padding_passes(self):
  row=next(x for x in FACTS if x['abi']=='arm64-v8a');r=m.elf(reported_prefix(row),row['bytes'],row['abi'])
  self.assertFalse(r['alignment_problems']);self.assertEqual(48,r['relro_diagnostics'][0]['padding_beyond_LOAD_bytes'])
 def test_reported_x86_64_graphics_padding_passes(self):
  row=next(x for x in FACTS if x['abi']=='x86_64');r=m.elf(reported_prefix(row),row['bytes'],row['abi'])
  self.assertFalse(r['alignment_problems']);self.assertEqual(3480,r['relro_diagnostics'][0]['padding_beyond_LOAD_bytes'])
 def test_padded_relro_with_writable_bytes_in_next_protected_page_is_rejected(self):
  row=json.loads(json.dumps(FACTS[0]));x=row['load_segments'][-1];x.update(virtual_address=25000,offset=25000%16384)
  prefix=reported_prefix(row)
  self.assertIn('RELRO_next_writable_LOAD_shares_trailing_page',m.elf(prefix,row['bytes'],row['abi'])['alignment_problems'])
 def test_writable_prefix_before_relro_is_rejected(self):
  segments=[load(),load(off=0x1000,addr=0x5000,files=0x800,mem=0x800,flags=6),(0x6474e552,4,0x1100,0x5100,0,0x100,0x700,1)]
  self.assertIn('RELRO_prefix_writable_data_in_16KiB_page',self.decode(binary(segments=segments))['alignment_problems'])
 def test_padding_cannot_cover_another_declared_load(self):
  row=json.loads(json.dumps(FACTS[0]));x=row['load_segments'][-1];x.update(virtual_address=24550,offset=24550%16384)
  self.assertIn('RELRO_padding_range_unverified',m.elf(reported_prefix(row),row['bytes'],row['abi'])['alignment_problems'])
 def test_padding_cannot_grow_beyond_alignment_envelope(self):
  row=json.loads(json.dumps(FACTS[0]));row['relro_segments'][0]['memory_bytes']=10000
  self.assertIn('RELRO_padding_range_unverified',m.elf(reported_prefix(row),row['bytes'],row['abi'])['alignment_problems'])
 def test_relro_file_mapping_mismatch_remains_unverified(self):
  row=json.loads(json.dumps(FACTS[0]));row['relro_segments'][0]['offset']+=1
  self.assertIn('RELRO_containment_unverified',m.elf(reported_prefix(row),row['bytes'],row['abi'])['alignment_problems'])
 def test_reported_padded_layouts_pass_full_synthetic_apk_path(self):
  for row in FACTS:
   with self.subTest(abi=row['abi']):
    r=self.inspect(data=bytes(reported_prefix(row)),name='lib/'+row['abi']+'/libsealite_jni.so')
    self.assertTrue(r['static_checks_ready_for_review'],r['problem_codes'])
    self.assertEqual('P07D1',r['inspector_revision'])
 def test_exclusive_cli_output_and_input_remain_unchanged(self):
  path=apk(self.root/'valid.apk');before=path.read_bytes();output=self.root/'report.json'
  cmd=[sys.executable,'-I',str(p),'--apk',str(path),'--output',str(output)]
  r=subprocess.run(cmd,capture_output=True,text=True);self.assertEqual(0,r.returncode,r.stdout+r.stderr);report=output.read_bytes()
  self.assertNotIn(str(self.root),report.decode());self.assertEqual(before,path.read_bytes())
  r=subprocess.run(cmd,capture_output=True,text=True);self.assertNotEqual(0,r.returncode);self.assertEqual(report,output.read_bytes())
if __name__=='__main__':unittest.main(verbosity=2)
