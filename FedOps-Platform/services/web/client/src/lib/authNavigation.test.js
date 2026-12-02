import {
  loginPathFor,
  returnPathFromSearch,
  safeFedOpsReturnPath,
} from './authNavigation';

describe('authNavigation', () => {
  test('keeps FedOps routes and their query string', () => {
    expect(safeFedOpsReturnPath('/fedops/console/task?scope=joined'))
      .toBe('/fedops/console/task?scope=joined');
  });

  test('rejects external and lookalike paths', () => {
    expect(safeFedOpsReturnPath('https://example.com/fedops/task')).toBe('/fedops/console');
    expect(safeFedOpsReturnPath('//example.com/fedops/task')).toBe('/fedops/console');
    expect(safeFedOpsReturnPath('/fedops.example/task')).toBe('/fedops/console');
  });

  test('maps pre-move console paths to /fedops/console', () => {
    expect(safeFedOpsReturnPath('/fedops/task?scope=joined')).toBe('/fedops/console/task?scope=joined');
    expect(safeFedOpsReturnPath('/fedops')).toBe('/fedops/console');
  });

  test('does not create a login redirect loop', () => {
    expect(loginPathFor('/fedops/console/login')).toBe('/fedops/console/login');
  });

  test('round-trips an encoded internal return path', () => {
    const loginPath = loginPathFor('/fedops/console/registry/owner/example?tab=files');
    expect(returnPathFromSearch(loginPath.split('?')[1]))
      .toBe('/fedops/console/registry/owner/example?tab=files');
  });
});
