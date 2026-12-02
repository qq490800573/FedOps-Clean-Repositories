import { BadRequestException } from '@nestjs/common';
import { ConfigService } from '@nestjs/config';
import { Readable } from 'node:stream';
import { PlatformArtifactsService } from './platform-artifacts.service';
import { ObjectStorageService } from '../storage/object-storage.service';

describe('PlatformArtifactsService', () => {
  const uploads: Buffer[] = [];
  let storage: {
    list: jest.Mock;
    getObjectStream: jest.Mock;
    putStream: jest.Mock;
  };
  let service: PlatformArtifactsService;

  beforeEach(() => {
    uploads.length = 0;

    storage = {
      list: jest.fn().mockResolvedValue([]),
      getObjectStream: jest.fn().mockResolvedValue(null),
      putStream: jest.fn().mockImplementation(
        async (_bucket, _key, stream: Readable) => {
          const chunks: Buffer[] = [];

          for await (const chunk of stream) {
            chunks.push(Buffer.from(chunk));
          }

          uploads.push(Buffer.concat(chunks));
        },
      ),
    };

    const config = {
      get: jest.fn().mockReturnValue(undefined),
    };

    service = new PlatformArtifactsService(
      storage as unknown as ObjectStorageService,
      config as unknown as ConfigService,
    );
  });

  it('uploads binary content under an isolated prefix', async () => {
    const body = Buffer.from([0, 1, 2, 255]);

    await service.upload(
      'test-task',
      'model.onnx',
      Readable.from([body]),
      'application/octet-stream',
      '4',
    );

    expect(uploads[0]).toEqual(body);
    expect(storage.putStream).toHaveBeenCalledWith(
      'fedops-models',
      'platform-artifacts/test-task/model.onnx',
      expect.anything(),
      'application/octet-stream',
    );
  });

  it('rejects a truncated upload', async () => {
    await expect(
      service.upload(
        'test-task',
        'model.onnx',
        Readable.from([Buffer.from('abc')]),
        'application/octet-stream',
        '5',
      ),
    ).rejects.toThrow('ARTIFACT_CONTENT_LENGTH_MISMATCH');
  });

  it('rejects uploads exceeding declared length', async () => {
    await expect(
      service.upload(
        'test-task',
        'model.onnx',
        Readable.from([Buffer.from('abcdef')]),
        'application/octet-stream',
        '3',
      ),
    ).rejects.toThrow('ARTIFACT_SIZE_LIMIT_EXCEEDED');
  });

  it('requires a content length', async () => {
    await expect(
      service.upload(
        'test-task',
        'model.onnx',
        Readable.from([Buffer.from('abc')]),
        'application/octet-stream',
      ),
    ).rejects.toBeInstanceOf(BadRequestException);
  });

  it('rejects path traversal', async () => {
    await expect(
      service.download('test-task', '../secret'),
    ).rejects.toBeInstanceOf(BadRequestException);
  });

  it('accepts immutable artifact filenames longer than 128 chars', async () => {
    const filename = 'a'.repeat(194);

    await service.upload(
      'test-task',
      filename,
      Readable.from([Buffer.from('ok')]),
      'application/octet-stream',
      '2',
    );

    expect(uploads[0].toString()).toBe('ok');
  });
});
