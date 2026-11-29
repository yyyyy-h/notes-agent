import { fireEvent, render, screen } from '@testing-library/react';
import { expect, it } from 'vitest';
import PlanGraph from './PlanGraph';

it('将短支路靠近汇合点，并在说明中保留间接前置关系', () => {
  const order = ['英雄定位', '补刀', '兵线', '视野', '对线基础'];
  const prerequisite = (from: string, to: string, why = '') => ({ from, to, type: 'prerequisite', why });
  render(<PlanGraph plan={{
    goal: '对线基础',
    order,
    nodes: order.map((name) => ({ name, status: 'unknown', why: '' })),
    rationale: '',
    edges: [
      prerequisite('英雄定位', '补刀'),
      prerequisite('补刀', '兵线'),
      prerequisite('兵线', '对线基础'),
      prerequisite('视野', '对线基础'),
      prerequisite('英雄定位', '对线基础', '换血取舍依赖英雄定位'),
      prerequisite('补刀', '对线基础', '经济优势帮助对线'),
    ],
  }} />);
  expect(screen.getByText('兵线', { selector: '[data-plan-node] strong' }).closest('ul')).toBe(screen.getByText('视野', { selector: '[data-plan-node] strong' }).closest('ul'));
  expect(screen.getByText('间接前置见关系说明')).toBeInTheDocument();
  fireEvent.click(screen.getByText('关系说明'));
  expect(screen.getByRole('list', { name: '节点关系说明' })).toHaveTextContent('换血取舍依赖英雄定位');
});
