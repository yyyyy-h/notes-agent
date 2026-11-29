import { fireEvent, render, screen } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import GraphView from './GraphView';

afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

it('分开重叠的语义节点，并支持平移、缩放和回到全图', async () => {
  vi.spyOn(SVGElement.prototype, 'getBoundingClientRect').mockReturnValue(new DOMRect(0, 0, 900, 600));
  vi.stubGlobal('fetch', vi.fn(async () => Response.json({
    nodes: ['甲', '乙', '丙'].map((name) => ({ id: name, name, status: 'unknown', x: 100, y: 100 })),
    edges: [{ from: '甲', to: '乙', type: 'prerequisite', layer: 'plan' }],
  })));
  render(<GraphView />);
  const first = await screen.findByRole('button', { name: '甲' });
  const second = screen.getByRole('button', { name: '乙' });
  const rect = (node: HTMLElement) => {
    const box = node.querySelector('rect')!;
    return [box.getAttribute('x'), box.getAttribute('y')];
  };
  expect(rect(first)).not.toEqual(rect(second));

  const graph = screen.getByLabelText('知识图谱画布');
  const drawing = graph.querySelector('g[transform]')!;
  const overview = drawing.getAttribute('transform');
  fireEvent.keyDown(graph, { key: 'ArrowRight' });
  expect(drawing.getAttribute('transform')).not.toEqual(overview);
  fireEvent.click(screen.getByRole('button', { name: '放大图谱' }));
  expect(graph.parentElement).toHaveTextContent('125%');
  fireEvent.click(screen.getByRole('button', { name: '查看全图' }));
  expect(drawing.getAttribute('transform')).toEqual(overview);
  fireEvent.click(first);
  expect(first).toHaveAttribute('aria-pressed', 'true');
  expect(screen.getByText('1 条关系')).toBeInTheDocument();
});
