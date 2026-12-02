import { createHash } from 'node:crypto';
import { Readable } from 'node:stream';
import { ConfigService } from '@nestjs/config';
import { ConflictException, UnauthorizedException, UnprocessableEntityException } from '@nestjs/common';
import { PlatformArtifactsService } from './platform-artifacts.service';
import { PlatformArtifactsController } from './platform-artifacts.controller';
import { ObjectStorageService } from '../storage/object-storage.service';

const TASK = '6afb1b27b53e9d0c4c392e29';
const DATA = Buffer.from('safe content');
const SHA = createHash('sha256').update(DATA).digest('hex');
const FILE = `source-${'a'.repeat(64)}-${'b'.repeat(64)}-${SHA}`;
const KEY = `platform-artifacts/${TASK}/files/${FILE}`;
const TOKEN = 'z'.repeat(48);

describe('PlatformArtifacts hardened storage', () => {
  const storage = {
    putFileIfAbsent: jest.fn(),
    getObjectStream: jest.fn(),
  };
  const config = { get: jest.fn((name: string) =>
    name === 'PLATFORM_ARTIFACT_INTERNAL_TOKEN' ? TOKEN : undefined),
  };
  const service = new PlatformArtifactsService(
    storage as unknown as ObjectStorageService,
    config as unknown as ConfigService,
  );
  const controller = new PlatformArtifactsController(
    service, config as unknown as ConfigService,
  );
  beforeEach(() => {
    jest.clearAllMocks();
    storage.putFileIfAbsent.mockResolvedValue(true);
  });

  it('writes only to isolated key after verified stream digest', async () => {
    await expect(service.upload(TASK, FILE, Readable.from([DATA]))).resolves.toEqual({ key: KEY, filename: FILE });
    expect(storage.putFileIfAbsent).toHaveBeenCalledWith(
      'fedops-tasks', KEY, expect.any(String), DATA.length, 'application/octet-stream',
    );
  });

  it('rejects forged SHA256 before storage', async () => {
    const bad = FILE.slice(0, -64) + '0'.repeat(64);
    await expect(service.upload(TASK, bad, Readable.from([DATA]))).rejects.toBeInstanceOf(UnprocessableEntityException);
    expect(storage.putFileIfAbsent).not.toHaveBeenCalled();
  });

  it('rejects invalid path/task identity', async () => {
    await expect(service.upload('../task', FILE, Readable.from([DATA]))).rejects.toThrow();
    await expect(service.upload(TASK, '../file', Readable.from([DATA]))).rejects.toThrow();
    expect(storage.putFileIfAbsent).not.toHaveBeenCalled();
  });

  it('permits idempotent existing bytes without overwriting', async () => {
    storage.putFileIfAbsent.mockResolvedValue(false);
    storage.getObjectStream.mockResolvedValue({ stream: Readable.from([DATA]) });
    await expect(service.upload(TASK, FILE, Readable.from([DATA]))).resolves.toBeDefined();
    expect(storage.putFileIfAbsent).toHaveBeenCalledTimes(1);
  });

  it('rejects conflicting existing bytes', async () => {
    storage.putFileIfAbsent.mockResolvedValue(false);
    storage.getObjectStream.mockResolvedValue({ stream: Readable.from([Buffer.from('altered')]) });
    await expect(service.upload(TASK, FILE, Readable.from([DATA]))).rejects.toBeInstanceOf(ConflictException);
  });

  it('fails closed when no token is supplied', () => {
    expect(() => controller.upload(TASK, FILE, Readable.from([DATA]) as never, 'application/octet-stream'))
      .toThrow(UnauthorizedException);
    expect(storage.putFileIfAbsent).not.toHaveBeenCalled();
  });

  it('rejects wrong token and wrong content type', () => {
    expect(() => controller.upload(TASK, FILE, Readable.from([DATA]) as never,
      'application/octet-stream', 'wrong')).toThrow(UnauthorizedException);
    expect(() => controller.upload(TASK, FILE, Readable.from([DATA]) as never,
      'application/json', TOKEN)).toThrow();
  });

  it('uses the exact isolated key when reading', async () => {
    storage.getObjectStream.mockResolvedValue(null);
    await service.download(TASK, FILE);
    expect(storage.getObjectStream).toHaveBeenCalledWith('fedops-tasks', KEY);
  });
});
