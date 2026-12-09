import { Module } from '@nestjs/common';
import { StorageModule } from '../storage/storage.module';
import { PlatformArtifactsController } from './platform-artifacts.controller';
import { PlatformArtifactsService } from './platform-artifacts.service';

@Module({
  imports: [StorageModule],
  controllers: [PlatformArtifactsController],
  providers: [PlatformArtifactsService],
})
export class PlatformArtifactsModule {}
