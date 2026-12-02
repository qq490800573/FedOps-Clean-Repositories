# Local state tracking policy

PR0 stores no credentials or business data. Both new repositories have local .git/info/exclude entries for /.local-state/ and /.local-secrets/. A fresh clone must recreate these exclusions before local state exists; PR1 must promote equivalent reviewed ignore rules if these roots become operational. Only explicit reviewed paths may be staged. Never add force/recursive blanket staging for a workspace containing local state.
