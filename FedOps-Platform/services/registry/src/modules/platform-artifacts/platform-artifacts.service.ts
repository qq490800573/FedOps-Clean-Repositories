import {
  BadRequestException, ConflictException, Injectable,
  PayloadTooLargeException, UnprocessableEntityException,
} from '@nestjs/common';
import { ConfigService } from '@nestjs/config';
import { createHash } from 'node:crypto';
import { createReadStream, createWriteStream } from 'node:fs';
import { mkdtemp, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { pipeline } from 'node:stream/promises';
import { Transform, type Readable } from 'node:stream';
import { ObjectStorageService } from '../storage/object-storage.service';

const MAX_BYTES = 2 * 1024 * 1024 * 1024;
const FILE_PATTERN = /^([A-Za-z0-9_-]{1,128})-([a-f0-9]{64})-([a-f0-9]{64})$/;

/** Storage only; never resolves or mutates Task/Release/Campaign identity. */
@Injectable()
export class PlatformArtifactsService {
  private readonly bucket: string;
  constructor(private readonly storage: ObjectStorageService, config: ConfigService) {
    this.bucket = config.get<string>('AWS_S3_TASKS_BUCKET') ?? 'fedops-tasks';
  }

  private identity(taskId: string, filename: string): { key: string; sha: string } {
    if (!/^[a-f0-9]{24}$/i.test(taskId)) throw new BadRequestException('INVALID_TASK_ID');
    const match = FILE_PATTERN.exec(filename);
    if (!match) throw new BadRequestException('INVALID_PLATFORM_ARTIFACT_FILENAME');
    return { key: `platform-artifacts/${taskId}/files/${filename}`, sha: match[3] };
  }

  async upload(taskId: string, filename: string, body: Readable): Promise<{ key: string; filename: string }> {
    const { key, sha } = this.identity(taskId, filename);
    const folder = await mkdtemp(join(tmpdir(), 'fedops-platform-artifact-'));
    const tempFile = join(folder, 'verified-upload');
    try {
      const hash = createHash('sha256');
      let size = 0;
      const check = new Transform({
        transform(chunk: Buffer, _encoding, callback) {
          size += chunk.length;
          if (size > MAX_BYTES) {
            callback(new PayloadTooLargeException('PLATFORM_ARTIFACT_TOO_LARGE'));
            return;
          }
          hash.update(chunk);
          callback(null, chunk);
        },
      });
      await pipeline(body, check, createWriteStream(tempFile, { flags: 'wx' }));
      if (hash.digest('hex') !== sha) {
        throw new UnprocessableEntityException('PLATFORM_ARTIFACT_SHA256_MISMATCH');
      }

      // Atomic conditional create. No unconditional PUT and no check-then-write race.
      const written = await this.storage.putFileIfAbsent(
        this.bucket, key, tempFile, size, 'application/octet-stream',
      );
      if (!written) {
        // Idempotency is allowed only if the existing stored bytes are identical.
        const existing = await this.storage.getObjectStream(this.bucket, key);
        if (!existing) throw new ConflictException('PLATFORM_ARTIFACT_EXISTING_UNREADABLE');
        const stored = createHash('sha256');
        let storedSize = 0;
        for await (const chunk of existing.stream) {
          storedSize += chunk.length;
          if (storedSize > MAX_BYTES) {
            existing.stream.destroy();
            throw new ConflictException('PLATFORM_ARTIFACT_EXISTING_OVERSIZE');
          }
          stored.update(chunk);
        }
        if (storedSize !== size || stored.digest('hex') !== sha) {
          throw new ConflictException('PLATFORM_ARTIFACT_IMMUTABLE_CONFLICT');
        }
      }
      return { key, filename };
    } finally {
      await rm(folder, { recursive: true, force: true });
    }
  }

  async download(taskId: string, filename: string) {
    return this.storage.getObjectStream(this.bucket, this.identity(taskId, filename).key);
  }
}
