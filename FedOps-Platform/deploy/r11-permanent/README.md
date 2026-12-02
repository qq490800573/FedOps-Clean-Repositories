# FedOps R11 permanent runtime tools

The resolved Studio Compose configuration, TLS private material, and service environments are private host configuration at `$HOME/.config/fedops/r11-permanent/`, not Git content. Runtime code lives in the formal repositories. Existing Docker image, external volumes, network, workspace, API and port identities are preserved. The deployment tool does not build images, replace data, manage campaigns or alter Kubernetes resources.

- `bash run.sh --demo` checks current readiness. It deliberately does not certify FL, Flower TLS protocol, or Windows boot recovery.
- `bash run.sh --recover` starts only the identified Studio service and Backend/API gateway, without starting any Campaign. It fails on a foreign container/listener or missing persistent volume. It requires Docker, WSL and underlying platform infrastructure to be running. If a Windows PortProxy target changed, it reports a blocker. Explicit `bash run.sh --recover --repair-network` updates only the existing 8445 and 443 connect addresses after checking their original listen addresses and target ports. Windows administrator rights may be required. No firewall rule is changed. A changed Windows LAN address / certificate hostname remains a separate review.
- With a working systemd user manager, Backend and API gateway units are enabled. Otherwise recovery is manual. Windows autostart and full system reboot tests remain required; short-lived lab TLS certificates must be renewed before expiration. No TLS trust bypass is used.
- `lan_api.mjs` is promoted byte-for-byte from the verified previous LAN API implementation; it is not the Flower gateway.
- Do not commit private configuration, credentials, logs or audit files. Full clean build, dependency certification, all services' startup closure and real FL regression are separate final gates.


R4-R3: if the original configured and live Studio bind source are directories and the mounted target is a directory, use the verified local 5602 listener explicit --token-file argument (the confirmed path only). No token rotation or service restart; validate new and recovery binds. Actual Folder Opener authenticated operation and permanent service migration remain pending.
