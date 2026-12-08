'use client';

import { Table, type TableProps } from 'antd';
import type { ComponentProps } from 'react';

function RecordsTable({ className, ...props }: ComponentProps<'table'>) {
  return <table {...props} className={['cwnu-admin-records', className].filter(Boolean).join(' ')} />;
}

const recordComponents = { table: RecordsTable };

export function AdminTable<RecordType extends object>(props: TableProps<RecordType>) {
  const { columns, rowSelection, expandable, virtual, components, sticky, scroll, showHeader } = props;
  const labelledColumns = columns?.every(column =>
    !('children' in column) && typeof column.title === 'string'
    && !column.sorter && !column.filters && !column.filterDropdown && !column.onHeaderCell,
  );
  if (!columns?.length || !labelledColumns || virtual || components || sticky || scroll?.y || showHeader === false) {
    return <Table {...props} />;
  }

  const adaptiveColumns = columns.map(column => ({
    ...column,
    onCell: (record: RecordType, index?: number) => ({
      ...column.onCell?.(record, index),
      'data-admin-cell-label': column.title,
      'data-admin-cell-actions': column.title === '操作' ? '' : undefined,
    }),
  }));

  const selection = rowSelection && {
    ...rowSelection,
    getCheckboxProps: (record: RecordType) => ({ 'aria-label': '选择此记录', ...rowSelection.getCheckboxProps?.(record) }),
    getTitleCheckboxProps: () => ({ 'aria-label': '全选当前页', ...rowSelection.getTitleCheckboxProps?.() }),
  };

  return (
    <Table
      {...props}
      columns={adaptiveColumns}
      rowSelection={selection}
      components={recordComponents}
      className={['cwnu-admin-table--records', props.className].filter(Boolean).join(' ')}
    />
  );
}
