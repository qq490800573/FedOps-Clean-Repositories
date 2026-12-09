export const PYTHON_EXECUTION_CONTRACTS = Object.freeze({
  LEGACY: 'main-python-legacy',
  MAINCOMPAT: 'maincompat-python/1',
});

export const isSupportedPythonExecutionContract = (value) =>
  Object.values(PYTHON_EXECUTION_CONTRACTS).includes(value);

export const requirePythonExecutionContract = (value) => {
  if (!isSupportedPythonExecutionContract(value)) {
    const error = new Error('PYTHON_EXECUTION_CONTRACT_UNVERIFIED');
    error.status = 409;
    throw error;
  }
  return value;
};

export const resolveRecordedPythonExecutionContract = ({
  allocation = null,
  campaignRun = null,
} = {}) => {
  const allocationContract = allocation?.contractVersion;
  const campaignContract = campaignRun?.contractVersion;

  if (allocationContract && campaignContract &&
      allocationContract !== campaignContract) {
    const error = new Error('PYTHON_EXECUTION_CONTRACT_MISMATCH');
    error.status = 409;
    throw error;
  }

  return requirePythonExecutionContract(
    allocationContract || campaignContract
  );
};
