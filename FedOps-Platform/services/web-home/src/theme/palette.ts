// FedOps2-Console(Mantis)에서 차용한 팔레트 빌더. 정본: FedOps2-Console/src/themes/palette.ts
// 차이: Console은 Ant Design 10단계 배열을 하드코딩하지만, 여기서는 색마다 시드 하나에서
// @ant-design/colors.generate()로 10단계를 생성한다. 시드를 생략한 색은 AntD 프리셋 시드를 쓰며,
// 프리셋 배열 자체가 같은 알고리즘의 산출물이라 generate(프리셋 시드) === 프리셋 배열이다.
import { generate, presetPalettes } from '@ant-design/colors';
import ThemeOption from './themeOption';
import { extendPaletteWithChannels } from './colorUtils';

export type BrandSeeds = {
  /** primary 시드. 10단계 중 인덱스 5(main)가 이 값이 된다. */
  primary: string;
  /** secondary 시드. 생략하면 그레이 스케일에서 매핑한다(Console 기본 동작). */
  secondary?: string;
  /** 시맨틱 색 시드. 생략하면 PRESET_SEEDS(AntD red/gold/cyan/green)를 쓴다. */
  error?: string;
  warning?: string;
  info?: string;
  success?: string;
};

/** 시드 생략 시 쓰는 Ant Design 프리셋 시드(각 프리셋 배열의 인덱스 5). */
export const PRESET_SEEDS = {
  error: presetPalettes.red[5], // #f5222d
  warning: presetPalettes.gold[5], // #faad14
  info: presetPalettes.cyan[5], // #13c2c2
  success: presetPalettes.green[5], // #52c41a
} as const;

const greyAscent = ['#fafafa', '#bfbfbf', '#434343', '#1f1f1f'];

function buildGrey(): string[] {
  const greyPrimary = [
    '#ffffff',
    '#fafafa',
    '#f5f5f5',
    '#f0f0f0',
    '#d9d9d9',
    '#bfbfbf',
    '#8c8c8c',
    '#595959',
    '#262626',
    '#141414',
    '#000000',
  ];
  const greyConstant = ['#fafafb', '#e6ebf1'];

  return [...greyPrimary, ...greyAscent, ...greyConstant];
}

export function buildPalette(seeds: BrandSeeds) {
  const grey = buildGrey();
  const lightColors = {
    primary: generate(seeds.primary),
    secondary: seeds.secondary ? generate(seeds.secondary) : undefined,
    error: generate(seeds.error ?? PRESET_SEEDS.error),
    warning: generate(seeds.warning ?? PRESET_SEEDS.warning),
    info: generate(seeds.info ?? PRESET_SEEDS.info),
    success: generate(seeds.success ?? PRESET_SEEDS.success),
    grey,
  };
  const lightPaletteColor = ThemeOption(lightColors);

  const commonColor = { common: { black: '#000', white: '#fff' } };

  const extendedLight = extendPaletteWithChannels(lightPaletteColor);
  const extendedCommon = extendPaletteWithChannels(commonColor);

  return {
    light: {
      mode: 'light',
      ...extendedCommon,
      ...extendedLight,
      text: {
        primary: (extendedLight as any).grey[700],
        secondary: (extendedLight as any).grey[500],
        disabled: (extendedLight as any).grey[400],
      },
      action: { disabled: (extendedLight as any).grey[300] },
      divider: (extendedLight as any).grey[200],
      background: {
        paper: (extendedLight as any).grey[0],
        default: (extendedLight as any).grey.A50,
      },
    },
  };
}
