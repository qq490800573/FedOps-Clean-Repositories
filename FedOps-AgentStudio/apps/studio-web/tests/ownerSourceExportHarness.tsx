import {useState} from 'react'
import {createRoot} from 'react-dom/client'
import OwnerSourceExportCard from '../src/features/workspace/OwnerSourceExportCard'
function Harness(){const [project,setProject]=useState('first');return <main><button onClick={()=>setProject(p=>p==='first'?'second':'first')}>Switch Task</button><OwnerSourceExportCard key={project} projectId={'local:'+project} onExported={()=>{}}/></main>}
createRoot(document.getElementById('root')!).render(<Harness/> )
