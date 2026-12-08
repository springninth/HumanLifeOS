"""Group exported observations for review; does not create canonical transactions."""
import json,re,hashlib
from collections import defaultdict,Counter
from datetime import datetime
from decimal import Decimal,InvalidOperation
from pathlib import Path

ROOT=Path(__file__).resolve().parents[1]/'data/finance/incoming/2026-09-21'
def pick(d,*keys):return next((d[k].strip() for k in keys if d.get(k)), '')
def timestamp(value):
    digits=[int(x) for x in re.findall(r'\d+',value)]
    return datetime(*(digits+[0]*(6-len(digits)))).isoformat(sep=' ')
def amount(value):
    try:return format(Decimal(value.replace('¥','').replace('￥','').replace(',','')).quantize(Decimal('.01')),'f')
    except InvalidOperation:return value

def main():
    rows=json.loads((ROOT/'platform-rows.json').read_text(encoding='utf-8'))
    groups=defaultdict(list);excluded=Counter();invalid=[];stats={};hints=Counter()
    for row in rows:
        name=Path(row['file']).name
        platform='wechat' if name.startswith('微信') else 'alipay' if name.startswith('支付宝') else None
        if not platform:excluded[row['file']]+=1;continue
        d=row['data'];identifier=pick(d,'交易单号','交易订单号','交易号').strip("'\t ")
        if not identifier or re.search(r'(?i)\d\.\d+e[+-]\d+',identifier):invalid.append({'file':row['file'],'row':d['_row'],'reason':'missing_or_scientific_id'});continue
        direction=pick(d,'收/支')
        normalized={'time':timestamp(pick(d,'交易时间','交易创建时间')),'direction':direction,'amount':amount(pick(d,'金额(元)','金额（元）','金额')),'status':pick(d,'当前状态','交易状态')}
        # Retain alternative statuses/amounts/times under the same identifier for review.
        groups[(platform,identifier,direction)].append({'file':row['file'],'sheet':row['sheet'],'row':d['_row'],'normalized':normalized})
    details=[]
    for (platform,identifier,direction),observations in groups.items():
        variants={json.dumps(o['normalized'],ensure_ascii=False,sort_keys=True) for o in observations}
        details.append({'platform':platform,'transaction_id':identifier,'direction':direction,'observations':observations,'variant_count':len(variants)})
    for platform in ('wechat','alipay'):
        bucket=[d for d in details if d['platform']==platform]
        observations=[o for d in bucket for o in d['observations']]
        stats[platform]={'observations':len(observations),'id_direction_groups':len(bucket),'repeated_groups':sum(len(d['observations'])>1 for d in bucket),'extra_observations':sum(len(d['observations'])-1 for d in bucket),'variant_groups':sum(d['variant_count']>1 for d in bucket),'earliest':min((o['normalized']['time'] for o in observations),default=None),'latest':max((o['normalized']['time'] for o in observations),default=None)}
    inventory=json.loads((ROOT/'inventory.json').read_text(encoding='utf-8'))
    manifest=json.loads((ROOT/'manifest.json').read_text(encoding='utf-8-sig'))
    byte_groups=defaultdict(list)
    for f in manifest['files']:byte_groups[f['sha256']].append(f['relative_path'])
    summary={'scope':'仅按平台交易编号和收支方向分组，保留全部原始观察；不是已去重后的正式收支或资金总额。','files':len(manifest['files']),'bytes':sum(f['bytes'] for f in manifest['files']),'extensions':dict(Counter(f['extension'] for f in inventory)),'platforms':stats,'excluded_derived_workbooks':dict(excluded),'invalid_ids':invalid,'exact_file_duplicates':[v for v in byte_groups.values() if len(v)>1],'pdfs':[{'path':i['path'],'pages':i.get('pages'),'bank':i.get('bank')} for i in inventory if i['extension']=='.pdf'],'inspection_errors':[i['path'] for i in inventory if 'error' in i]}
    (ROOT/'overlap-groups.json').write_text(json.dumps(details,ensure_ascii=False,indent=2),encoding='utf-8')
    (ROOT/'audit-summary.json').write_text(json.dumps(summary,ensure_ascii=False,indent=2),encoding='utf-8')
    print(json.dumps(summary,ensure_ascii=False,indent=2))

if __name__=='__main__':main()
