import { useEffect, useRef, useState, type ReactNode } from "react";
import "./FilterInput.scss";
import { createPortal } from "react-dom";
export type FilterOption = { value: string; label: string };
type Base = { label: string; disabled?: boolean; invalid?: boolean };
function Field({label, invalid, children}: Base & {children: ReactNode}) {
  return <label className={`filter-field${invalid ? " is-invalid" : ""}`}><span className="filter-field-label">{label}</span>{children}</label>;
}
export function FilterSelect({label, value, onChange, options, placeholder, disabled, invalid}: Base & {value: string; onChange: (value: string) => void; options: FilterOption[]; placeholder?: string}) {
  return <Field label={label} invalid={invalid}><select className="filter-input" aria-label={label} aria-invalid={invalid || undefined} value={value} disabled={disabled} onChange={e=>onChange(e.target.value)}>{placeholder && <option value="">{placeholder}</option>}{options.map(o=><option key={o.value} value={o.value}>{o.label}</option>)}</select></Field>;
}
export function FilterDate({label, value, onChange, min, max, invalid}: Base & {value: string; onChange: (value: string) => void; min?: string; max?: string}) {
  return <Field label={label} invalid={invalid}><input className="filter-input filter-date" type="date" aria-label={label} aria-invalid={invalid || undefined} value={value} min={min} max={max} onChange={e=>onChange(e.target.value)}/></Field>;
}
export function FilterSearch({label, value, onChange, placeholder}: Base & {value: string; onChange: (value: string) => void; placeholder: string}) {
  return <Field label={label}><input className="filter-input filter-search" type="search" aria-label={label} placeholder={placeholder} value={value} onChange={e=>onChange(e.target.value)}/></Field>;
}
export function FilterCheck({label, checked, disabled, onChange}: Base & {checked: boolean; onChange: (value: boolean) => void}) {
  return <label className="filter-check"><input type="checkbox" checked={checked} disabled={disabled} onChange={e=>onChange(e.target.checked)}/><span>{label}</span></label>;
}
export function FilterMultiSelect({label, options, value, onChange, placeholder, disabled}: Base & {options: FilterOption[]; value: string[]; onChange: (value: string[]) => void; placeholder: string}) {
  const [open,setOpen]=useState(false);
  const [query,setQuery]=useState("");
  const root=useRef<HTMLDivElement>(null);
  const optionsRoot=useRef<HTMLDivElement>(null);
  const [position,setPosition]=useState({top:0,left:0});
  useEffect(()=>{
    if(!open)return;
    const close=(e:PointerEvent)=>{if(!root.current?.contains(e.target as Node) && !optionsRoot.current?.contains(e.target as Node))setOpen(false);};
    const escape=(e:KeyboardEvent)=>{if(e.key==="Escape"){e.stopPropagation();setOpen(false);root.current?.querySelector<HTMLButtonElement>("button")?.focus();}};
    const reposition=()=>{const rect=root.current?.getBoundingClientRect();if(rect)setPosition({left:Math.max(8,Math.min(rect.left,window.innerWidth-296)),top:Math.max(8,Math.min(rect.bottom+7,window.innerHeight-300))});};
    reposition();window.addEventListener("resize",reposition);window.addEventListener("scroll",reposition,true);
    document.addEventListener("pointerdown",close);document.addEventListener("keydown",escape,true);
    return()=>{window.removeEventListener("resize",reposition);window.removeEventListener("scroll",reposition,true);document.removeEventListener("pointerdown",close);document.removeEventListener("keydown",escape,true);};
  },[open]);
  useEffect(()=>{const close=()=>setOpen(false);window.addEventListener("timeline-filters-layout",close);return()=>window.removeEventListener("timeline-filters-layout",close);},[]);
  return <div ref={root} className="filter-field filter-multi"><span className="filter-field-label">{label}</span><button className="filter-input" type="button" disabled={disabled} aria-label={label} aria-expanded={open} onClick={()=>setOpen(v=>!v)}>{value.length ? `${value.length} selected` : "All"}<span aria-hidden="true">⌄</span></button>
    {open && createPortal(<div ref={optionsRoot} className="filter-options" style={{position:"fixed",top:position.top,left:position.left,right:"auto"}} role="group" aria-label={`${label} options`}><FilterSearch label={label} value={query} onChange={setQuery} placeholder={placeholder}/>{options.filter(o=>o.label.toLowerCase().includes(query.toLowerCase())).map(o=><FilterCheck key={o.value} label={o.label} checked={value.includes(o.value)} onChange={checked=>onChange(checked ? [...value,o.value] : value.filter(v=>v!==o.value))}/>)}{!options.some(o=>o.label.toLowerCase().includes(query.toLowerCase())) && <small>No matches</small>}</div>, document.body)}
  </div>;
}
