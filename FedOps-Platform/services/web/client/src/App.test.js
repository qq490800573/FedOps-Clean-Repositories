import fs from 'fs';
import path from 'path';

test('Console routes do not claim the separately deployed Home path', () => {
  const source = fs.readFileSync(path.join(__dirname, 'App.js'), 'utf8');
  expect(source).toContain('path="/fedops/console/login"');
  expect(source).toContain('path="/fedops/console/registry"');
  expect(source).toContain('path="/fedops/console/task"');
  expect(source).not.toContain('path="/fedops"');
  expect(source).not.toContain('path="/fedops/*"');
  expect(source).toContain('<Navigate to="/fedops/console/task" replace');
  expect(source).not.toContain("import MainPage");
  expect(source).not.toContain("import BlogPage");
});
