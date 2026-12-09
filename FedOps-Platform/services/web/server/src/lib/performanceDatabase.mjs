// Explicit metrics database selection; business models stay on their original connection.
export function performanceDatabase(connection, database = process.env.FEDOPS_PERFORMANCE_DATABASE) {
  if (database === undefined || database === '' || database === connection.name) return connection;
  if (typeof database !== 'string' || !/^[A-Za-z0-9_-]+$/.test(database)) {
    throw new Error('Invalid FEDOPS_PERFORMANCE_DATABASE');
  }
  return connection.useDb(database, { useCache: true });
}
