// Isolated browser test harness; never included in the production entry point.
import React, { useState } from 'react'
import { createRoot } from 'react-dom/client'
import { I18nProvider } from '../src/app/i18n'
import { ValidationView } from '../src/features/workspace/WorkspaceScreen'
import ReleaseReadinessCard from '../src/features/workspace/ReleaseReadinessCard'
import AndroidDeploymentReminder from '../src/features/workspace/AndroidDeploymentReminder'
import '../src/index.css'
import '../src/features/workspace/androidConversion.css'
const fixtureProject={localProjectId:'local:ui-fixture',name:'CalorieTest · UI fixture',hasFedOpsTask:true,taskBinding:{taskId:'task-fixture',workspaceRole:'owner',runtimeKey:'ui-fixture',displayName:'CalorieTest'},path:'/isolated',files:[]}
function Harness(){
 const [view,setView]=useState(new URLSearchParams(location.search).get('view')??'python')
 const [task,setTask]=useState('task-fixture')
 const scope={serverId:'fixture-server',accountKey:'fixture-account',localProjectId:'local:ui-fixture',taskId:task}
 return <I18nProvider><main style={{padding:20,maxWidth:1240,margin:'auto',color:'var(--studio-text)'}}>
 <div style={{padding:8,background:'var(--studio-yellow-dim)',color:'var(--studio-yellow)',marginBottom:16}}>Isolated UI test fixture — no live business operations</div>
 <nav><button onClick={()=>setView('python')}>Task Test</button><button onClick={()=>setView('android')}>Android Tab</button><button onClick={()=>setTask(t=>t==='task-fixture'?'other-task':'task-fixture')}>Switch fixture Task</button></nav>
 {view==='python'?<ValidationView project={fixtureProject as any} environment={{status:'ready',name:'Python',pythonVersion:'3.11',environmentId:'fixture-env'} as any} onWorkspaceChanged={async()=>{}} androidEntry={<AndroidDeploymentReminder projectId="local:ui-fixture" taskId={task} scope="fixture-server:fixture-account" onPrepare={()=>setView('android')} />}/>:<><header className="android-page-header"><h2>Android Model Conversion</h2><p>Published Source → Conversion &amp; Integrity → Owner Review → Artifact Publication → Device Delivery</p></header><ReleaseReadinessCard scope={scope} onRead={()=>{}} /></>}
 </main></I18nProvider>
}
createRoot(document.getElementById('root')!).render(<Harness/> )
