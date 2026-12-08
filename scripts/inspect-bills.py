"""Read copied bill files and write a structural inventory. Never edits source workbooks."""
import argparse, csv, io, json, re, zipfile
from pathlib import Path
from collections import Counter
from datetime import date, datetime
import openpyxl

DEFAULT_ROOT = Path(__file__).resolve().parents[1] / 'data/finance/incoming/2026-09-21'

def text(value):
    if value is None: return ''
    if isinstance(value, (date, datetime)): return value.isoformat(sep=' ') if isinstance(value, datetime) else value.isoformat()
    return str(value).strip().strip('\ufeff')

def inspect_rows(rows):
    header_at = None
    for i, row in enumerate(rows[:60]):
        fields = [text(v) for v in row]
        if ('交易时间' in fields or '交易创建时间' in fields) and any('金额' in v for v in fields):
            header_at = i; break
    if header_at is None:
        return {'kind':'manual_or_unknown', 'populated_rows':sum(any(text(v) for v in r) for r in rows), 'first_labels':[[text(v)[:60] for v in r[:10]] for r in rows[:3]]}, []
    fields = [text(v) for v in rows[header_at]]
    data=[]
    for n, row in enumerate(rows[header_at+1:], header_at+2):
        values=[text(v) for v in row]
        record=dict(zip(fields,values))
        time=next((v for k,v in record.items() if '交易时间' in k or k=='交易创建时间'),'')
        if not re.match(r'^20\d{2}[-/]\d{1,2}[-/]\d{1,2}',time): continue
        record['_row']=n; data.append(record)
    times=[]
    for d in data:
        value=next(v for k,v in d.items() if '交易时间' in k or k=='交易创建时间')
        parts=[int(p) for p in re.findall(r'\d+',value)]
        try:times.append(datetime(*(parts+[0]*(6-len(parts)))).isoformat(sep=' '))
        except ValueError:pass
    return {'kind':'platform_export','header_row':header_at+1,'headers':fields,'rows':len(data),'earliest':min(times,default=None),'latest':max(times,default=None)},data

def main(root):
    inventory=[]; records=[]
    for path in sorted((root/'originals').rglob('*')):
        if not path.is_file(): continue
        item={'path':path.relative_to(root/'originals').as_posix(),'extension':path.suffix.lower()}
        try:
            if path.suffix.lower() in ('.xlsx','.xlsm'):
                book=openpyxl.load_workbook(path,read_only=True,data_only=True,keep_links=False)
                item['sheets']=[]
                for sheet in book:
                    info,data=inspect_rows(list(sheet.iter_rows(values_only=True)))
                    item['sheets'].append({'name':sheet.title,**info})
                    records.extend({'file':item['path'],'sheet':sheet.title,'data':d} for d in data)
                book.close()
            elif path.suffix.lower()=='.csv':
                raw=path.read_bytes()
                for encoding in ('utf-8-sig','gb18030'):
                    try: decoded=raw.decode(encoding);break
                    except UnicodeDecodeError: continue
                else: raise ValueError('unsupported text encoding')
                info,data=inspect_rows(list(csv.reader(io.StringIO(decoded))))
                item.update(info);item['encoding']=encoding
                records.extend({'file':item['path'],'sheet':None,'data':d} for d in data)
            elif path.suffix.lower()=='.pdf':
                from pypdf import PdfReader
                reader=PdfReader(path);item['encrypted']=reader.is_encrypted
                if reader.is_encrypted and not reader.decrypt(''):item['status']='password_required'
                else:
                    item['pages']=len(reader.pages)
                    first=reader.pages[0].extract_text() or ''
                    item['bank']='中国银行' if '中国银行' in first else '未确定'
                    item['first_page_text_characters']=len(first)
                    item['first_page_header']=first[:450]
            elif path.suffix.lower()=='.zip':
                with zipfile.ZipFile(path) as z:item['entries']=[{'name':x.filename,'bytes':x.file_size,'encrypted':bool(x.flag_bits&1)} for x in z.infolist()]
            else:item['status']='reference_only_not_executed'
        except Exception as e:item['error']=type(e).__name__+': '+str(e)
        inventory.append(item)
    (root/'inventory.json').write_text(json.dumps(inventory,ensure_ascii=False,indent=2),encoding='utf-8')
    (root/'platform-rows.json').write_text(json.dumps(records,ensure_ascii=False,indent=2),encoding='utf-8')
    for i in inventory:
        print(json.dumps({k:v for k,v in i.items() if k not in ('first_page_header','entries','sheets')},ensure_ascii=False))
        for s in i.get('sheets',[]): print(json.dumps({'sheet':s['name'],**{k:v for k,v in s.items() if k not in ('name','first_labels')}},ensure_ascii=False))
    print('platform_rows',len(records))

if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('--batch-dir',type=Path,default=DEFAULT_ROOT)
    main(parser.parse_args().batch_dir.resolve())
