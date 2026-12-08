export function canonicalProfileUserId(value: string) {
  if (!/^\d{1,19}$/.test(value)) return null;
  const id = value.replace(/^0+/, '');
  return id && (id.length < 19 || id <= '9223372036854775807') ? id : null;
}

export function profileEditorReturnPath(userId: string, value: string | string[] | undefined) {
  return typeof value === 'string' && /^\/contest\/signup\/[1-9]\d{0,18}#signup-actions$/.test(value)
    ? value
    : `/profile/${userId}`;
}
