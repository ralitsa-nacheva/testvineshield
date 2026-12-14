#!/usr/bin/env python3
"""Read-only bounded APK/native alignment inspection. Never runs ADB, extracts, signs or edits APKs."""
from pathlib import Path, PurePosixPath
from datetime import datetime, timezone
import argparse, hashlib, json, stat, struct, zipfile, zlib

PAGE=16384
MAX_APK=512*1024*1024
MAX_NATIVE=256*1024*1024
MAX_NATIVE_TOTAL=512*1024*1024
MAX_ENTRIES=20000
MAX_LIBS=256
MAX_HEADER=65536
ABI={'arm64-v8a':(2,183),'x86_64':(2,62),'armeabi-v7a':(1,40),'x86':(1,3)}
class Rejected(ValueError): pass
def require(value,code):
    if not value: raise Rejected(code)
def digest_file(path):
    h=hashlib.sha256()
    with path.open('rb') as f:
        for chunk in iter(lambda:f.read(1024*1024),b''):h.update(chunk)
    return h.hexdigest()
def relro_analysis(loads,relro):
    """Check actual writable ranges against rounded protection pages, allowing unmapped tail padding.
    Not a complete Android linker simulation (segment/VMA extension and compat mode are external).
    """
    problems=[];details=[]
    for r in relro:
        start=r['virtual_address'];end=start+r['memory_bytes']
        if r['memory_bytes']==0:continue
        protected_start=start//PAGE*PAGE;protected_end=(end+PAGE-1)//PAGE*PAGE
        # RELRO's file-backed part must map into one writable LOAD with matching file/VA geometry.
        witnesses=[x for x in loads if x['writable'] and x['virtual_address']<=start<x['virtual_address']+x['memory_bytes']
            and x['offset']<=r['offset'] and r['offset']+r['file_bytes']<=x['offset']+x['file_bytes']
            and start-x['virtual_address']==r['offset']-x['offset']]
        detail={'start':start,'end':end,'protected_start':protected_start,'protected_end':protected_end}
        details.append(detail)
        if len(witnesses)!=1:
            problems.append('RELRO_containment_unverified');continue
        witness=witnesses[0];load_end=witness['virtual_address']+witness['memory_bytes']
        detail['writable_LOAD_end']=load_end;detail['padding_beyond_LOAD_bytes']=max(0,end-load_end)
        if end>load_end:
            # Linkers can round p_memsz beyond the final declared bytes. Accept only bounded padding
            # within the LOAD's alignment envelope, with no other declared LOAD occupying that tail.
            boundary=max(PAGE,witness['alignment'])
            if end>((load_end+boundary-1)//boundary)*boundary or any(
                x is not witness and x['memory_bytes'] and max(load_end,x['virtual_address'])<min(end,x['virtual_address']+x['memory_bytes']) for x in loads):
                problems.append('RELRO_padding_range_unverified')
        for x in loads:
            if not x['writable'] or x['memory_bytes']==0:continue
            lo=max(protected_start,x['virtual_address']);hi=min(protected_end,x['virtual_address']+x['memory_bytes'])
            if lo>=hi:continue
            if lo<min(hi,start):problems.append('RELRO_prefix_writable_data_in_16KiB_page')
            if max(lo,end)<hi:
                problems.append('RELRO_trailing_writable_data_in_16KiB_page' if x is witness else 'RELRO_next_writable_LOAD_shares_trailing_page')
    return sorted(set(problems)),details

def elf(prefix,size,abi):
    require(len(prefix)>=16 and prefix[:4]==b'\x7fELF','not_ELF')
    bits=prefix[4];require(bits in (1,2) and prefix[5]==1 and prefix[6]==1,'unsupported_ELF_encoding')
    fmt='<16sHHIQQQIHHHHHH' if bits==2 else '<16sHHIIIIIHHHHHH'
    header_size=struct.calcsize(fmt);require(len(prefix)>=header_size,'truncated_ELF_header')
    h=struct.unpack_from(fmt,prefix)
    require(h[1]==3 and h[3]==1 and h[8]==header_size,'unsupported_ELF_header')
    require(abi in ABI and (bits,h[2])==ABI[abi],'ELF_ABI_mismatch')
    phoff,phsize,count=h[5],h[9],h[10]
    require(phsize==(56 if bits==2 else 32) and 1<=count<=256,'unsupported_program_headers')
    require(header_size<=phoff and phoff+count*phsize<=min(size,len(prefix),MAX_HEADER),'program_headers_out_of_bounds')
    loads=[];relro=[]
    for i in range(count):
        x=struct.unpack_from('<IIQQQQQQ' if bits==2 else '<IIIIIIII',prefix,phoff+i*phsize)
        if bits==2:kind,flags,off,addr,_,filesz,memsz,align=x
        else:kind,off,addr,_,filesz,memsz,flags,align=x
        if kind not in (1,0x6474e552):continue
        require(off<=size and filesz<=size-off and memsz>=filesz and addr+memsz<(1<<(64 if bits==2 else 32)), 'invalid_segment_bounds')
        require(align in (0,1) or (align&(align-1)==0 and off%align==addr%align),'invalid_segment_alignment')
        record={'offset':off,'virtual_address':addr,'file_bytes':filesz,'memory_bytes':memsz,'alignment':align,'writable':bool(flags&2)}
        (loads if kind==1 else relro).append(record)
    require(loads,'missing_LOAD_segment')
    problems=[]
    if any(x['alignment']<PAGE for x in loads):problems.append('LOAD_alignment_below_16KiB')
    relro_problems,diagnostics=relro_analysis(loads,relro)
    problems.extend(relro_problems)
    return {'elf_bits':64 if bits==2 else 32,'machine':h[2],'load_segments':loads,'relro_segments':relro,'relro_diagnostics':diagnostics,
            'alignment_problems':sorted(set(problems))}

def local_data_offset(stream,info,apk_size):
    stream.seek(info.header_offset);raw=stream.read(30)
    require(len(raw)==30,'truncated_ZIP_local_header')
    x=struct.unpack('<4s5H3I2H',raw)
    require(x[0]==b'PK\x03\x04' and x[2]==info.flag_bits and x[3]==info.compress_type,'ZIP_header_mismatch')
    name=stream.read(x[9]);require(len(name)==x[9],'truncated_ZIP_name')
    try:name=name.decode('utf-8' if x[2]&0x800 else 'cp437')
    except UnicodeError:raise Rejected('invalid_ZIP_name')
    require(name==info.filename,'ZIP_name_mismatch')
    offset=info.header_offset+30+x[9]+x[10]
    require(offset<=apk_size and info.compress_size<=apk_size-offset,'ZIP_data_out_of_bounds')
    return offset

def bounded_zip_directory(path,size):
    # ZipFile constructs its directory at open time, so bound it before that allocation.
    with path.open('rb') as f:
        f.seek(max(0,size-65577));tail=f.read(65577)
    i=tail.rfind(b'PK\x05\x06')
    require(i>=0 and i+22<=len(tail),'ZIP_end_record_missing')
    require(i<20 or tail[i-20:i-16]!=b'PK\x06\x07','ZIP64_directory_unsupported')
    x=struct.unpack_from('<4s4H2IH',tail,i)
    require(i+22+x[7]==len(tail),'unsupported_ZIP_end_record')
    require(x[1]==x[2]==0 and x[3]==x[4],'multi_disk_ZIP_unsupported')
    require(x[4]!=65535 and x[5]!=0xffffffff and x[6]!=0xffffffff,'ZIP64_directory_unsupported')
    require(x[4]<=MAX_ENTRIES and x[5]<=8*1024*1024,'ZIP_directory_limit')
    require(x[6]+x[5]<=size-len(tail)+i,'ZIP_directory_out_of_bounds')

def inspect_apk(path):
    result={'schema':1,'stage':'P07D','inspector_revision':'P07D1','collected_at_utc':datetime.now(timezone.utc).isoformat(),
      'apk_sha256':None,'apk_bytes':None,'native_libraries':[],'problem_codes':[],
      'static_checks_ready_for_review':False,'runtime_16KiB_acceptance':'not_determined',
      'installed_binary_provenance':'not_collected','signature_manifest_AAB_acceptance':'not_checked',
      'limits':['Static selected ELF LOAD/RELRO and native ZIP offset checks only; not a full ELF/linker/APK/signature validator.',
                'No ADB, SDK tools, APK extraction/modification, app-data or key access.',
                '32-bit library alignments are informational; readiness gates the shipped64-bit native libraries.',
                'Compressed libraries require extraction/manifest review; APK Analyzer/zipalign and actual16KiB runtime remain separate.']}
    try:
        require(not path.is_symlink() and path.is_file(),'regular_APK_required')
        before=path.stat();require(0<before.st_size<=MAX_APK,'APK_size_limit')
        result['apk_bytes']=before.st_size;result['apk_sha256']=digest_file(path)
        bounded_zip_directory(path,before.st_size)
        with zipfile.ZipFile(path) as archive,path.open('rb') as raw:
            entries=archive.infolist();require(len(entries)<=MAX_ENTRIES,'ZIP_entry_limit')
            names=[x.filename for x in entries];require(len(names)==len(set(names)),'duplicate_ZIP_entry')
            require('AndroidManifest.xml' in names,'APK_manifest_missing')
            for name in names:
                require('\x00' not in name and '\\' not in name and not name.startswith('/') and '..' not in PurePosixPath(name).parts,'unsafe_ZIP_path')
            libraries=[x for x in entries if x.filename.startswith('lib/') and x.filename.endswith('.so')]
            require(0<len(libraries)<=MAX_LIBS,'native_library_count')
            require(sum(x.file_size for x in libraries)<=MAX_NATIVE_TOTAL,'native_total_limit')
            for info in sorted(libraries,key=lambda x:x.filename):
                parts=info.filename.split('/');require(len(parts)==3 and parts[1] in ABI and 1<=len(parts[2])<=160,'unsupported_native_path')
                require(all(c.isascii() and (c.isalnum() or c in '._+-') for c in parts[2]),'unsupported_native_name')
                require(not stat.S_ISLNK(info.external_attr>>16),'native_symlink')
                require(not info.flag_bits&1 and info.compress_type in (zipfile.ZIP_STORED,zipfile.ZIP_DEFLATED),'unsupported_native_storage')
                require(0<info.file_size<=MAX_NATIVE,'native_size_limit')
                offset=local_data_offset(raw,info,before.st_size)
                h=hashlib.sha256();prefix=bytearray();total=0
                with archive.open(info) as lib:
                    while True:
                        chunk=lib.read(1024*1024)
                        if not chunk:break
                        total+=len(chunk);require(total<=info.file_size and total<=MAX_NATIVE,'native_read_limit')
                        h.update(chunk)
                        if len(prefix)<MAX_HEADER:prefix.extend(chunk[:MAX_HEADER-len(prefix)])
                require(total==info.file_size,'native_size_mismatch')
                row={'path':info.filename,'abi':parts[1],'bytes':total,'sha256':h.hexdigest(),
                     'compression':'stored' if info.compress_type==zipfile.ZIP_STORED else 'deflated',
                     'zip_data_offset':offset,'stored_zip_aligned_16KiB':None if info.compress_type else offset%PAGE==0}
                try:row.update(elf(prefix,total,parts[1]));row['parse_problem']=None
                except Rejected as error:row['parse_problem']=str(error);row['alignment_problems']=[]
                result['native_libraries'].append(row)
            after=path.stat();require((before.st_size,before.st_mtime_ns)==(after.st_size,after.st_mtime_ns),'APK_changed_during_read')
            problems=result['problem_codes'];native64=[x for x in result['native_libraries'] if ABI[x['abi']][0]==2]
            if not native64:problems.append('no_64bit_native_libraries')
            for abi in {x['abi'] for x in native64}:
                if not any(x['abi']==abi and x['path'].endswith('/libsealite_jni.so') for x in native64):problems.append('Sealite_missing_from_shipped_64bit_ABI')
            for row in result['native_libraries']:
                if row['parse_problem']:problems.append('native_ELF_parse_problem')
                if ABI[row['abi']][0]!=2:continue
                if row['alignment_problems']:problems.append('native_64bit_alignment_problem')
                if row['stored_zip_aligned_16KiB'] is False:problems.append('stored_64bit_ZIP_unaligned')
                if row['compression']=='deflated':problems.append('compressed_64bit_manifest_review_required')
            result['problem_codes']=sorted(set(problems))
            result['static_checks_ready_for_review']=not result['problem_codes']
    except Rejected as error:result['problem_codes']=sorted(set(result['problem_codes']+[str(error)]))
    except (OSError,ValueError,RuntimeError,zipfile.BadZipFile,NotImplementedError,struct.error,EOFError,zlib.error):
        result['problem_codes']=sorted(set(result['problem_codes']+['APK_read_or_format_error']))
    if result['problem_codes']:result['static_checks_ready_for_review']=False
    return result

def main():
    parser=argparse.ArgumentParser(description=__doc__);parser.add_argument('--apk',type=Path,required=True);parser.add_argument('--output',type=Path,required=True);args=parser.parse_args()
    output=args.output.absolute();root=Path(__file__).resolve().parents[1]
    if output.exists() or output.is_symlink() or output.resolve()==args.apk.resolve():parser.error('Choose a new evidence filename; no existing file is overwritten.')
    if any(p==output.resolve() or p in output.resolve().parents for p in (root/'.git',root/'shared/src')):parser.error('Choose an output outside source/version-control folders.')
    result=inspect_apk(args.apk)
    output.parent.mkdir(parents=True,exist_ok=True)
    with output.open('x',encoding='utf-8') as f:json.dump(result,f,indent=2);f.write('\n')
    print('APK static checks ready for review:',result['static_checks_ready_for_review'])
    print('Native libraries:',len(result['native_libraries']),'problem codes:',','.join(result['problem_codes']) or 'none')
    print('Runtime16KiB, installed binary, signature/manifest/AAB acceptance are not determined.')
    return 0 if result['static_checks_ready_for_review'] else 2
if __name__=='__main__':raise SystemExit(main())
