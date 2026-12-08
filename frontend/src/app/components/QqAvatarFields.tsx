'use client';

import { Col, Form, Input, Select } from 'antd';

export default function QqAvatarFields() {
  const form = Form.useFormInstance();
  const number = Form.useWatch('qqNumber', form) as string | undefined;
  return <>
    <Col xs={24} md={12}>
      <Form.Item name="qqNumber" label="QQ 号（选填）" rules={[{ pattern: /^[1-9][0-9]{4,11}$/, message: '请输入 5 至 12 位 QQ 号' }]}>
        <Input allowClear inputMode="numeric" maxLength={12} autoComplete="off" onChange={event => {
          if (!event.target.value) form.setFieldValue('avatarSource', 'upload');
        }} />
      </Form.Item>
    </Col>
    <Col xs={24} md={12}>
      <Form.Item name="avatarSource" label="头像来源">
        <Select options={[
          { value: 'upload', label: '自定义头像' },
          { value: 'qq', label: '同步 QQ 头像', disabled: !number || !/^[1-9][0-9]{4,11}$/.test(number) },
        ]} />
      </Form.Item>
    </Col>
  </>;
}
