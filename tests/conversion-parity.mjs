// SPDX-License-Identifier: MIT
// Generate the server oracle with the shipped browser engine, not a second test implementation.
import { readFile, mkdir, writeFile } from 'node:fs/promises';
import { dirname } from 'node:path';
import { GlyphConverter } from '../web/engine.js';

const dictionary=JSON.parse(await readFile(new URL('../dictionary/data/dictionary.json',import.meta.url),'utf8'));
const rules=JSON.parse(await readFile(new URL('../dictionary/data/lexicon.json',import.meta.url),'utf8'));
const synthetic={A:['B'],B:['C'],'乾':['干','乾'],'彷':['彷','仿'],'沈':['沈','沉'],'沒':['没'],'陽':['阳'],'𠀀':['一'],e:['E'],'❤':['心'],'👩':['女']};
const rule=(character,candidate,...contexts)=>({character,candidate,contexts});
const cases=[
  '', 'A𠀀乾🙂', '乾\uFE00乾\u{E0100}𠀀\u{E01EF}e\u0301❤️👩‍💻\r\n乾',
  '水乾\u{E0100}燥 水\uFE00乾 乾燥乾坤沈沒沈陽',
  '乾果，乾果酒，乾物，乾', '乾彷', '乾乾净净𠀀乾', '乾隆乾坤乾燥乾淨沈沒沈陽彷彿',
];
const syntheticRules=[rule('乾','干','干燥','干果','干物','干仿','干干净净','𠀀干'),rule('乾','乾','乾坤','乾果酒','乾物'),rule('彷','仿','干仿'),rule('沈','沉','沉没'),rule('沈','沈','沈阳')];
const all=Object.keys(dictionary);
const defaultCases=[...cases,...rules.flatMap(r=>r.contexts.map(c=>c.replaceAll(r.candidate,r.character)))];
// Exercise every shipped mapping, plus deterministic mixtures of ambiguous neighbours.
for(let at=0;at<all.length;at+=256)defaultCases.push(all.slice(at,at+256).join(''));
let seed=1979;const alphabet=[...Object.entries(dictionary).filter(([,v])=>v.length>1).map(([k])=>k),'🙂','𠀀','乾','沈','\n'];
for(let i=0;i<100;i++){let input='';for(let j=0;j<80;j++){seed=(Math.imul(seed,1664525)+1013904223)>>>0;input+=alphabet[seed%alphabet.length];}defaultCases.push(input);}
const groups=[{dictionary:synthetic,rules:syntheticRules,inputs:cases},{dictionary,rules,inputs:defaultCases}].map(({dictionary,rules,inputs})=>{
  rules=rules.map(({character,candidate,contexts})=>({character,candidate,contexts}));
  const converter=new GlyphConverter(dictionary,rules);
  return {dictionary,rules,cases:inputs.flatMap(input=>['one2one','one2many'].map(mode=>({input,mode,expected:converter.setMode(mode).convert(input)})))};
});
await mkdir(dirname(process.argv[2]),{recursive:true});
await writeFile(process.argv[2],JSON.stringify(groups));
