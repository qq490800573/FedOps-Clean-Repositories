import {
  Controller, Get, Headers, NotFoundException, Param, Put, Req, Res,
  StreamableFile, UnauthorizedException, UnsupportedMediaTypeException,
} from '@nestjs/common';
import { ConfigService } from '@nestjs/config';
import { timingSafeEqual } from 'node:crypto';
import type { Request, Response } from 'express';
import { PlatformArtifactsService } from './platform-artifacts.service';

/** Storage-only API. Credentials are separate from Source Approval keys. */
@Controller({ path: 'registry/platform-artifacts', version: '1' })
export class PlatformArtifactsController {
  constructor(
    private readonly artifacts: PlatformArtifactsService,
    private readonly config: ConfigService,
  ) {}

  private authorize(token: string | undefined) {
    const expected = this.config.get<string>('PLATFORM_ARTIFACT_INTERNAL_TOKEN');
    const suppliedBytes = Buffer.from(token ?? '', 'utf8');
    const expectedBytes = Buffer.from(expected ?? '', 'utf8');
    if (!expected || expectedBytes.length < 32 ||
        suppliedBytes.length !== expectedBytes.length ||
        !timingSafeEqual(suppliedBytes, expectedBytes)) {
      throw new UnauthorizedException('PLATFORM_ARTIFACT_UNAUTHORIZED');
    }
  }

  @Put(':taskId/files/:filename')
  upload(
    @Param('taskId') taskId: string,
    @Param('filename') filename: string,
    @Req() request: Request,
    @Headers('content-type') contentType?: string,
    @Headers('x-fedops-artifact-token') token?: string,
  ) {
    this.authorize(token);
    if ((contentType ?? '').split(';')[0].trim().toLowerCase() !== 'application/octet-stream') {
      throw new UnsupportedMediaTypeException('ARTIFACT_OCTET_STREAM_REQUIRED');
    }
    return this.artifacts.upload(taskId, filename, request);
  }

  @Get(':taskId/files/:filename')
  async download(
    @Param('taskId') taskId: string,
    @Param('filename') filename: string,
    @Res({ passthrough: true }) response: Response,
    @Headers('x-fedops-artifact-token') token?: string,
  ): Promise<StreamableFile> {
    this.authorize(token);
    const found = await this.artifacts.download(taskId, filename);
    if (!found) throw new NotFoundException('PLATFORM_ARTIFACT_NOT_FOUND');
    response.set({
      'Content-Type': found.contentType ?? 'application/octet-stream',
      ...(found.contentLength !== undefined ? { 'Content-Length': String(found.contentLength) } : {}),
      'Cache-Control': 'no-store',
    });
    return new StreamableFile(found.stream);
  }
}
