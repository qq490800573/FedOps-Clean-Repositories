import fedopsLogo from '../assets/fedops-logo.png'

export default function FedOpsLogo({ size = 32 }: { size?: number }) {
  return (
    <img
      aria-hidden="true"
      src={fedopsLogo}
      alt=""
      width={size}
      height={size}
      style={{
        display: 'block',
        width: size,
        height: size,
        flexShrink: 0,
        objectFit: 'contain',
      }}
    />
  )
}
