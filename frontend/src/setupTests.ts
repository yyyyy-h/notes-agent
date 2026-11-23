import '@testing-library/jest-dom/vitest';

// jsdom 不实现 scrollIntoView，聊天视图里会用到；测试环境补一个空实现。
if (typeof Element !== 'undefined' && Element.prototype.scrollIntoView === undefined) {
  Element.prototype.scrollIntoView = () => {};
}
