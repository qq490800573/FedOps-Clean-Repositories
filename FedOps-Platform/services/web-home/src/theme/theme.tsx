import { createTheme } from '@mui/material/styles';
import './fonts/fonts.css';
import { buildPalette } from '@theme/palette';
import Typography from '@theme/typography';

// palette·typography는 FedOps2-Console(Mantis)에서 차용. 정본: Console themes/.
// Console은 실제 'Public Sans'를 로드하지 않고 sans-serif로 fallback하므로 폰트 문자열만 맞춘다.

// 색은 여기 시드만 바꾼다. palette.ts가 Ant Design 알고리즘으로 10단계(lighter~900)를 생성하고,
// 시드가 곧 main이 된다.
//  - primary  : 필수. '#1677ff'는 AntD 기본 blue(Console과 동일).
//  - secondary: 선택. 생략하면 그레이 스케일(Console 기본). 유채색 보조색이 필요할 때만 시드를 준다.
//  - error / warning / info / success: 선택. 생략하면 AntD 프리셋 시드(red/gold/cyan/green).
const BRAND_SEEDS = {
  primary: '#006CEF',
  secondary: '#6EC1FD',
  // error: '#e11d48',
  // warning: '#f59e0b',
  info: '#5B7FA6', // 슬레이트 블루(확정). 대안: 딥 시안 '#0891B2' (더 선명, Primary와 구분 뚜렷)
  success: '#12B76A',
};

const basePalette = buildPalette(BRAND_SEEDS).light as any;

const Theme = createTheme({
  palette: {
    ...basePalette,
    text: {
      ...basePalette.text,
      primary: basePalette.grey[900],
      secondary: basePalette.grey[800],
    },
  },

  // ✅ 테마 글자 정리 (Console typography 스케일 차용)
  typography: Typography('Public Sans, sans-serif') as any,

  components: {
    MuiCssBaseline: {
      styleOverrides: (theme) => ({
        html: {
          scrollBehavior: 'smooth',
        },
        body: {
          lineHeight: 1.5,
          backgroundColor: theme.palette.background.default,
          color: theme.palette.text.primary,
          WebkitFontSmoothing: 'antialiased',
          MozOsxFontSmoothing: 'grayscale',
        },

        // Console typography엔 여백이 없으므로, 본문 제목 리듬은 여기서 보강.
        h1: { ...theme.typography.h1, margin: '1.2em 0 0.6em' },
        h2: { ...theme.typography.h2, margin: '1.1em 0 0.5em' },
        h3: { ...theme.typography.h3, margin: '1em 0 0.4em' },
        h4: theme.typography.h4,
        h5: theme.typography.h5,
        h6: theme.typography.h6,
        p: theme.typography.body1,

        em: {
          fontStyle: 'italic',
        },
        blockquote: {
          borderLeft: `4px solid ${theme.palette.divider}`,
          paddingLeft: '1em',
          color: theme.palette.text.secondary,
          fontStyle: 'italic',
          margin: '1em 0',
        },
        ol: {
          marginLeft: '1.5em',
          paddingLeft: '0.5em',
          listStyleType: 'decimal',
          ...theme.typography.body1,
        },
        ul: {
          marginLeft: '1.5em',
          paddingLeft: '0.5em',
          listStyleType: 'disc',
          ...theme.typography.body1,
        },
        li: {
          margin: '0.25em 0',
          ...theme.typography.body1,
        },
      }),
    },
  },
});

export default Theme;
