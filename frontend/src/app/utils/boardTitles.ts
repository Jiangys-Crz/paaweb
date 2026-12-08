export function formatBoardTitle(board: { title: string; sessionName?: string | null }) {
  const session = board.sessionName?.trim();
  return session && session !== board.title.trim() ? `${board.title} - ${session}` : board.title;
}

export function formatBoardSummaryTitle(board: { name: string; eventName?: string | null }) {
  return board.eventName ? formatBoardTitle({ title: board.eventName, sessionName: board.name }) : board.name;
}
