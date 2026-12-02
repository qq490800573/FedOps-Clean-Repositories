// FedOps2-Console(Mantis)에서 차용한 팔레트 매핑. 정본: FedOps2-Console/src/themes/theme/index.ts
// 차이: 모든 색을 palette.ts가 시드에서 생성한 10단계 배열로 받고, 같은 인덱스 규약(fromScale)으로 매핑한다.
// Mantis는 시맨틱 4색에 불규칙한 인덱스(error main=[4], dark=[7] 등)를 썼지만, 여기서는 "시드 = main"이
// 항상 성립하도록 6색 모두 primary 규약으로 통일했다.
import { pickContrastText } from './colorUtils';

// ==============================|| PRESET THEME - DEFAULT ||============================== //

type ColorScales = {
  primary: string[];
  secondary?: string[];
  error: string[];
  warning: string[];
  info: string[];
  success: string[];
  grey: string[];
};

/**
 * Ant Design 10단계 배열 → MUI 팔레트 색 하나.
 * 인덱스 배치는 Mantis primary 규약: light=[3], main=[5], dark=[6] (MUI가 Alert 배경·hover에 소비).
 */
function fromScale(scale: string[], darkText: string) {
  return {
    lighter: scale[0],
    100: scale[1],
    200: scale[2],
    light: scale[3],
    400: scale[4],
    main: scale[5],
    dark: scale[6],
    700: scale[7],
    darker: scale[8],
    900: scale[9],
    contrastText: pickContrastText(scale[5], darkText),
  };
}

export default function Default(colors: ColorScales) {
  const { primary, secondary, error, warning, info, success, grey } = colors;
  const greyColors = {
    0: grey[0],
    50: grey[1],
    100: grey[2],
    200: grey[3],
    300: grey[4],
    400: grey[5],
    500: grey[6],
    600: grey[7],
    700: grey[8],
    800: grey[9],
    900: grey[10],
    A50: grey[15],
    A100: grey[11],
    A200: grey[12],
    A400: grey[13],
    A700: grey[14],
    A800: grey[16],
  };
  // secondary 시드가 없으면 Console 기본과 같은 그레이 매핑
  const greySecondary = {
    lighter: greyColors[100],
    100: greyColors[100],
    200: greyColors[200],
    light: greyColors[300],
    400: greyColors[400],
    main: greyColors[500],
    600: greyColors[600],
    dark: greyColors[700],
    800: greyColors[800],
    darker: greyColors[900],
    A100: greyColors[0],
    A200: greyColors.A400,
    A300: greyColors.A700,
    contrastText: greyColors[0],
  };

  return {
    primary: fromScale(primary, greyColors[900]),
    secondary: secondary ? fromScale(secondary, greyColors[900]) : greySecondary,
    error: fromScale(error, greyColors[900]),
    warning: fromScale(warning, greyColors[900]),
    info: fromScale(info, greyColors[900]),
    success: fromScale(success, greyColors[900]),
    grey: greyColors,
  };
}
