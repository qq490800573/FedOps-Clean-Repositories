import {createRoot} from 'react-dom/client'
import {I18nProvider} from '../src/app/i18n'
import ReleaseReadinessCard from '../src/features/workspace/ReleaseReadinessCard'
import '../src/index.css'
createRoot(document.getElementById('root')!).render(<I18nProvider><ReleaseReadinessCard scope={{serverId:'fixture',accountKey:'account-fixture',localProjectId:'local:fixture',taskId:'task-fixture'}} releaseId={new URLSearchParams(location.search).get("default")==="1"?undefined:"release-r1"} onRead={()=>{}}/></I18nProvider>)
