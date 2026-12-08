import dayjs from 'dayjs';
import utc from 'dayjs/plugin/utc';

dayjs.extend(utc);

// Public board APIs return Beijing civil time with either a space or T separator.
export function boardTimeMs(value?: string | null): number {
  if (!value) return NaN;
  const match = /^(\d{4}-\d{2}-\d{2})(?:[ T](\d{2}:\d{2})(?::(\d{2})(?:\.(\d+))?)?)?(Z|[+-]\d{2}:?\d{2})?$/i.exec(value.trim());
  if (!match) return NaN;
  const [, date, hourMinute = '00:00', second = '00', fraction = '', zone = '+08:00'] = match;
  // Date.parse otherwise silently rolls e.g. February 30 into March.
  const civil = `${date}T${hourMinute}:${second}.${fraction.padEnd(3, '0').slice(0, 3)}`;
  const utcMs = Date.parse(`${civil}Z`);
  if (!Number.isFinite(utcMs) || new Date(utcMs).toISOString() !== `${civil}Z`) return NaN;
  const offset = zone.replace(/^([+-]\d{2})(\d{2})$/, '$1:$2');
  return Date.parse(civil + offset);
}

export function formatBoardTime(value: string | number | null | undefined, pattern: string): string {
  const epoch = typeof value === 'number' ? value : boardTimeMs(value);
  return Number.isFinite(epoch) ? dayjs.utc(epoch).utcOffset(480).format(pattern) : '—';
}
