import type { CSSProperties } from 'react';

interface Props {
  label: string;
  value: string;
  onChange: (value: string) => void;
  options: { value: string; label: string }[];
  disabled?: boolean;
  style?: CSSProperties;
}

export default function HonorYearSelect({ label, value, onChange, options, disabled, style }: Props) {
  return (
    <select
      aria-label={label}
      value={value}
      onChange={event => onChange(event.currentTarget.value)}
      disabled={disabled}
      style={{
        font: 'inherit', color: 'inherit', backgroundColor: 'var(--paper, white)',
        border: '1px solid var(--line, #d9d9d9)', borderRadius: 6, paddingInline: 10,
        minHeight: 36, maxWidth: '100%', ...style,
      }}
    >
      {options.map(option => <option key={option.value} value={option.value}>{option.label}</option>)}
    </select>
  );
}
