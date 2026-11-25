import type { TableProps } from 'antd';

/** The height limit includes the sticky header, which shares a table with the rows. */
export function boundedTableStyles(maxHeight: number) {
  return {
    content: { maxHeight, overflow: 'auto' },
    header: { wrapper: { position: 'sticky', top: 0, zIndex: 2 } },
  } satisfies TableProps['styles'];
}
