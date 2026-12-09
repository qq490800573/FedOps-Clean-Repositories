import { useId, type CSSProperties, type ReactNode } from 'react'
import { Button } from '../../ui/UIKit'

export function AndroidButton({
  variant, onClick, children, disabled, style,
  title, disabledReason, loading, type = 'button',
}: {
  variant: 'primary' | 'ghost' | 'danger' | 'success'
  onClick?: () => void
  children: ReactNode
  disabled?: boolean
  style?: CSSProperties
  title?: string
  disabledReason?: string
  loading?: boolean
  type?: 'button' | 'submit'
}) {
  const reasonId = useId()
  const unavailable = Boolean(disabled || loading)

  const button = (
    <span aria-busy={loading || undefined}>
      <Button
        variant={variant}
        onClick={unavailable ? undefined : onClick}
        disabled={unavailable}
        style={style}
        title={title}
        type={type}
      >
        {children}
      </Button>
    </span>
  )

  return disabledReason !== undefined
    ? (
      <span className="studio-button-explanation">
        {button}
        {unavailable && disabledReason && (
          <small id={reasonId}>{disabledReason}</small>
        )}
      </span>
    )
    : button
}
