import { useState } from 'react'
import { useStudio } from '../../app/StudioProvider'
import type { WorkspaceProject } from '../../api/workspace'
import type { AndroidReleaseTarget } from '../../api/deviceArtifacts'
import AndroidDeploymentReminder from './AndroidDeploymentReminder'
import AndroidArtifactsPanel from './AndroidArtifactsPanel'

function AndroidWorkflowForScope({
  project,
  scope,
}: {
  project: WorkspaceProject
  scope: string
}) {
  const [target, setTarget] = useState<AndroidReleaseTarget | null>(null)
  const taskId = project.taskBinding?.taskId

  if (!taskId) {
    return <p role="alert">A bound Task is required for Android Conversion.</p>
  }

  return (
    <section
      className="android-conversion-viewport"
      aria-label="Android Conversion Workspace"
      style={{ flex: "1 1 0%", minHeight: 0, minWidth: 0, overflowY: "auto", overflowX: "hidden", overscrollBehaviorY: "contain" }}
    >
      <AndroidDeploymentReminder
        projectId={project.localProjectId}
        taskId={taskId}
        scope={scope}
        onPrepare={setTarget}
      />
      <AndroidArtifactsPanel
        project={project}
        releaseTarget={target}
      />
    </section>
  )
}

export default function AndroidConversionWorkspace({
  project,
}: {
  project: WorkspaceProject
}) {
  const { bootstrap } = useStudio()
  const serverId = bootstrap?.session.server?.id ?? ''
  const accountKey = bootstrap?.session.accountKey ?? ''
  const taskId = project.taskBinding?.taskId ?? ''
  const scope = `${serverId}:${accountKey}`
  const identity = JSON.stringify([
    serverId,
    accountKey,
    project.localProjectId,
    taskId,
  ])

  if (project.taskBinding?.workspaceRole !== 'owner') {
    return <p role="alert">Task Owner authorization is required.</p>
  }

  if (!serverId || !accountKey || !taskId) {
    return <p role="status">Waiting for the current Task and Server identity.</p>
  }

  return (
    <AndroidWorkflowForScope
      key={identity}
      project={project}
      scope={scope}
    />
  )
}
