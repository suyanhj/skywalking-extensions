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
}
const validTime = (s: NativeSpan) => Number.isFinite(s.startTime) &&
  Number.isFinite(s.endTime) && s.endTime >= s.startTime;
const sameKind = (s: NativeSpan) => JSON.stringify([
  s.serviceCode,s.serviceInstanceName,s.component,s.endpointName,s.type,s.peer,
]);
const duration = (s: NativeSpan) => validTime(s) ? s.endTime-s.startTime : 0;

/** Port of the sibling grouping prototype, with ambiguous identities,
 * cycles and error descendants kept visible. Never mutate source spans. */
export function forest(spans: NativeSpan[]): Node[] {
  const nodes=spans.map((span,index):Node=>({
    span,key:spanKey(span)+'/'+index,parent:null,children:[],warning:'',hasError:span.isError!==false,
  }));
  const byKey=new Map<string,Node|null>();
  for(const n of nodes){
    const key=spanKey(n.span);
    byKey.set(key,byKey.has(key)?null:n);
  }
  for(const n of nodes){
    if(byKey.get(spanKey(n.span))!==n){n.warning='Duplicate identity';continue;}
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
  roots.sort(sort);
  for(const n of nodes)n.children.sort(sort);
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
export function timelineRows(roots:Node[],entry:Entry,full:boolean,fold:boolean,expanded:ReadonlySet<string>):TimelineRow[]{
  const all:Node[]=[];
  const pending=[...roots];
  while(pending.length){const n=pending.pop()!;all.push(n);for(const c of n.children)pending.push(c);}
  const matches=all.filter(n=>spanKey(n.span)===entry.key);
  const selected=matches.length===1?matches[0]:undefined;
  const start=entry.span.startTime,end=entry.span.endTime;
  // In response view exclude post-response work; switch to full to recover
  // every raw node, including unknown/cross-segment relations.
  const visible=(n:Node)=>full||spanKey(n.span)===entry.key||
    !validTime(n.span)||(n.span.startTime<=end&&n.span.endTime>=start);
  const group=(nodes:Node[],depth:number):TimelineRow[]=>{
    const out:TimelineRow[]=[];
    for(const n of nodes.filter(visible)){
      const last=out[out.length-1];
      const eligible=fold&&n.parent!==null&&!n.hasError&&spanKey(n.span)!==entry.key;
      const previous=last?.members[0];
      if(eligible&&last&&previous&&previous.parent===n.parent&&!previous.hasError&&
          spanKey(previous.span)!==entry.key&&sameKind(previous.span)===sameKind(n.span)){
        last.members.push(n);last.group=true;
      }else out.push({key:n.key,depth,members:[n],group:false});
    }
    return out;
  };
  const rows:TimelineRow[]=[];
  const tasks=group(full?roots:(selected?[selected]:matches),0).reverse();
  while(tasks.length){
    const row=tasks.pop()!;
    rows.push(row);
    if(row.group){
      if(expanded.has(row.key)){
        for(const n of [...row.members].reverse())tasks.push({key:n.key+'/member',depth:row.depth+1,members:[n],group:false});
      }
    }else{
      const n=row.members[0]!;
      tasks.push(...group(n.children,row.depth+1).reverse());
    }
  }
  return rows;
}
export function maxDuration(row:TimelineRow):number{
  return row.members.reduce((max,n)=>Math.max(max,duration(n.span)),0);
}
