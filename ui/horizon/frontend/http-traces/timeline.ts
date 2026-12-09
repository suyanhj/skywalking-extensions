// SPDX-License-Identifier: Apache-2.0
import type { NativeSpan } from '@/api/client';
import { parentKey, spanKey, type Entry } from './entry';

export interface Node {
  span: NativeSpan;
  key: string;
  parent: Node | null;
  children: Node[];
  warning: string;
  hasError: boolean;
}
export interface TimelineRow {
  key: string;
  depth: number;
  members: Node[];
  group: boolean;
  label?: string;
  expandedGroup?: { key:string; label:string; count:number };
  branch?: { collapsed:boolean; count:number; errors:number; uncertain:boolean };
}
const validTime = (s: NativeSpan) => Number.isFinite(s.startTime) &&
  Number.isFinite(s.endTime) && s.endTime >= s.startTime;
const sameKind = (s: NativeSpan) => JSON.stringify([
  s.segmentId,s.serviceCode,s.serviceInstanceName,s.component.trim().toLowerCase(),s.type?.toUpperCase(),
]);
const duration = (s: NativeSpan) => validTime(s) ? s.endTime-s.startTime : 0;
const isSqlSessionCall=(s:NativeSpan)=>s.component?.trim().toLowerCase()==='mybatis'&&
  /^(?:org\.apache\.ibatis\.session\.defaults\.)?DefaultSqlSession\.(?:select\w*|insert|update|delete)(?:\(|$)/.test(s.endpointName??'');

/** Port of the sibling grouping prototype, with ambiguous identities,
 * cycles and error descendants kept visible. Never mutate source spans. */
export function forest(spans: NativeSpan[], nativeDisplay = false): Node[] {
  const nodes=spans.map((span,index):Node=>({
    span,key:spanKey(span)+'/'+index,parent:null,children:[],warning:'',hasError:span.isError!==false,
  }));
  const byKey=new Map<string,Node|null>();
  for(const n of nodes){
    const key=spanKey(n.span);
    byKey.set(key,byKey.has(key)?null:n);
  }
  // Native display follows the official waterfall's segment/span lookup
  // and first resolvable reference. Analysis keeps the stricter trace-aware
  // parentKey. Ambiguous display paths stay unfolded and carry a warning.
  const nativeKeys=new Map<string,Node|null>();
  if(nativeDisplay)for(const n of nodes){
    const key=JSON.stringify([n.span.segmentId,n.span.spanId]);
    nativeKeys.set(key,nativeKeys.has(key)?null:n);
  }
  for(const n of nodes){
    if(byKey.get(spanKey(n.span))!==n){n.warning='Duplicate identity';continue;}
    if(nativeDisplay){
      const span=n.span;
      if(span.parentSpanId!==-1){
        n.parent=nativeKeys.get(JSON.stringify([span.segmentId,span.parentSpanId]))??null;
        if(!n.parent)n.warning='Missing or ambiguous parent';
      }else{
        const refs=span.refs??[];
        for(const ref of refs){
          const candidate=nativeKeys.get(JSON.stringify([ref.parentSegmentId,ref.parentSpanId]));
          if(candidate){n.parent=candidate;break;}
        }
        if(refs.length>1)n.warning='Multiple parent references';
        else if(refs.length&&!n.parent)n.warning='Unresolved parent reference';
      }
      if(n.parent&&parentKey(span)!==spanKey(n.parent.span))n.warning=n.warning||'Uncertain parent identity';
      continue;
    }
    const key=parentKey(n.span);
    if(key!==null){
      n.parent=byKey.get(key)??null;
      if(!n.parent)n.warning='Missing or ambiguous parent';
    }else if(n.span.refs?.length)n.warning='Unresolved parent reference';
  }
  for(const n of nodes){
    const seen=new Set<Node>([n]);
    for(let parent=n.parent;parent;parent=parent.parent){
      if(seen.has(parent)){n.parent=null;n.warning='Cyclic parent reference';break;}
      seen.add(parent);
    }
  }
  const roots:Node[]=[];
  for(const n of nodes){
    if(n.parent)n.parent.children.push(n);
    else roots.push(n);
  }
  const sort=(a:Node,b:Node)=>(validTime(a.span)?a.span.startTime:Infinity)-
    (validTime(b.span)?b.span.startTime:Infinity)||a.key.localeCompare(b.key);
  if(!nativeDisplay){roots.sort(sort);for(const n of nodes)n.children.sort(sort);}
  // Iterative post-order propagation avoids recursion overflow on deep traces.
  const order:Node[]=[];
  const pending=[...roots];
  while(pending.length){const n=pending.pop()!;order.push(n);for(const c of n.children)pending.push(c);}
  for(let i=order.length-1;i>=0;i--){
    const n=order[i]!;
    n.hasError=n.hasError||!!n.warning||!validTime(n.span)||n.children.some(c=>c.hasError);
  }
  return roots;
}
/** Only summarize consecutive siblings in their original order. The
 * summary is a UI control, never a new parent. Expanded rows retain
 * their original depth and every member traverses its OWN subtree.
 * Default folding targets repeated leaf calls and healthy SQL subtrees;
 * branch roots and error/protected paths remain readable.
 * Optional thread summaries cover consecutive actual sibling wrappers,
 * retaining the exact numbered wrapper and segment on expansion. */
export function timelineRows(roots:Node[],entry:Entry,full:boolean,fold:boolean,expanded:ReadonlySet<string>,matched:ReadonlySet<string>=new Set(),foldThreads=false,toggledBranches:ReadonlySet<string>=new Set()):TimelineRow[]{
  const all:Node[]=[];
  const pending=[...roots];
  while(pending.length){const n=pending.pop()!;all.push(n);for(const c of n.children)pending.push(c);}
  const start=entry.span.startTime,end=entry.span.endTime;
  const protectedNodes=new Set<Node>();
  for(const n of all){
    const kind=n.span.type?.toUpperCase()??'';
    // Preserve every service entry, error path and explicitly matched path.
    if(spanKey(n.span)!==entry.key&&!matched.has(spanKey(n.span))&&kind!=='ENTRY'&&!kind.includes('SERVER')&&kind!=='CONSUMER'&&!n.warning)continue;
    for(let a:Node|null=n;a&&!protectedNodes.has(a);a=a.parent)protectedNodes.add(a);
  }
  const visibleNodes=new Set<Node>();
  if(!full)for(const n of all){
    if(spanKey(n.span)===entry.key||!validTime(n.span)||(n.span.startTime<=end&&n.span.endTime>=start)){
      for(let a:Node|null=n;a&&!visibleNodes.has(a);a=a.parent)visibleNodes.add(a);
    }
  }
  const visible=(n:Node)=>full||visibleNodes.has(n);
  // A DefaultSqlSession call is one useful SQL inspection unit. Its
  // internal implementation steps are already a small, coherent subtree:
  // when opened, show them verbatim, without secondary folding controls.
  const sqlInternals=new Set<Node>();
  for(const n of all){
    if(n.parent&&(sqlInternals.has(n.parent)||isSqlSessionCall(n.parent.span)))sqlInternals.add(n);
  }
  function identity(n:Node):{signature:string;label:string}|null{
    const s=n.span;
    const component=s.component?.trim()??'',kind=s.type?.toUpperCase()??'';
    if(!fold||!n.parent||sqlInternals.has(n)||n.hasError||protectedNodes.has(n)||!component||
       /^(unknown|none|undefined|null|n\/a)$/i.test(component)||!kind)return null;
    // A wrapper is a real execution boundary, not just another Local span.
    // Never group wrappers by the generic JdkThreading component.
    if(/^SwRunnableWrapper\//.test(s.endpointName??'')||/^jdkthreading$/i.test(component)){
      if(!foldThreads||kind!=='LOCAL'||!/^jdkthreading$/i.test(component))return null;
      const m=/^(SwRunnableWrapper\/.+)-\d+$/.exec(s.endpointName??'');
      if(!m)return null;
      return {signature:JSON.stringify(['thread',s.traceId,s.serviceCode,s.serviceInstanceName,kind,m[1]]),label:m[1]!};
    }
    // A non-leaf span is an actual call boundary; its own children can
    // be folded, but never hide the parent merely because of its component.
    if(n.children.length)return null;
    return {signature:sameKind(s),label:component};
  }
  function group(nodes:Node[],depth:number):TimelineRow[]{
    const out:TimelineRow[]=[];
    let lastSignature:string|null=null;
    let last:TimelineRow|undefined;
    function finish(){
      if(last&&last.members.length===1){
        const n=last.members[0]!;
        last.key=n.key;last.group=false;last.label=undefined;
      }
      last=undefined;lastSignature=null;
    }
    for(const n of nodes){
      // A hidden sibling is still an ordering boundary, do not join runs
      // across it even when using the response-only filter.
      if(!visible(n)){finish();continue;}
      const id=identity(n);
      if(!id){finish();out.push({key:n.key,depth,members:[n],group:false});continue;}
      if(last&&lastSignature===id.signature){last.members.push(n);continue;}
      finish();
      last={key:'group:'+n.parent!.key+':'+n.key+':'+id.signature,depth,members:[n],group:true,label:id.label};
      lastSignature=id.signature;out.push(last);
    }
    finish();return out;
  }
  // Count visible descendants once in postorder, including error/unknown
  // status. A deliberately collapsed branch still exposes its hidden count.
  const counts=new Map<Node,{count:number;errors:number;uncertain:boolean}>();
  for(let i=all.length-1;i>=0;i--){
    const n=all[i]!;
    const info={count:0,errors:0,uncertain:false};
    for(const c of n.children){
      if(!visible(c))continue;
      const child=counts.get(c)!;
      info.count+=1+child.count;
      info.errors+=(c.span.isError===true?1:0)+child.errors;
      info.uncertain||=!!c.warning||!validTime(c.span)||typeof c.span.isError!=='boolean'||child.uncertain;
    }
    counts.set(n,info);
  }
  const rows:TimelineRow[]=[];
  const tasks=group(roots,0).reverse();
  while(tasks.length){
    const row=tasks.pop()!;
    if(row.group&&expanded.has(row.key)){
      // Replace the summary with the actual members. The first real row
      // carries the group toggle; no extra row or extra indentation.
      for(let i=row.members.length-1;i>=0;i--){
        const n=row.members[i]!;
        tasks.push({key:n.key,depth:row.depth,members:[n],group:false,
          expandedGroup:i===0?{key:row.key,label:row.label!,count:row.members.length}:undefined});
      }
      continue;
    }
    if(row.group){rows.push(row);continue;}
    const n=row.members[0]!,info=counts.get(n)!;
    if(fold&&info.count&&!sqlInternals.has(n)){
      // Only healthy SQL units start closed; do not hide error, uncertain,
      // matched or service-entry paths by default. Other branches start open.
      const defaultCollapsed=isSqlSessionCall(n.span)&&!n.hasError&&!protectedNodes.has(n);
      row.branch={...info,collapsed:defaultCollapsed!==toggledBranches.has(n.key)};
    }
    rows.push(row);
    if(!row.branch?.collapsed)tasks.push(...group(n.children,row.depth+1).reverse());
  }
  return rows;
}
export function maxDuration(row:TimelineRow):number{
  return row.members.reduce((max,n)=>Math.max(max,duration(n.span)),0);
}
