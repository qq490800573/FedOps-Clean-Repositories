import React, { useState } from 'react';
import {
  ThemeProvider,
  CssBaseline,
  Container,
  Typography,
  Divider,
  Stack,
  Grid,
  Paper,
  Chip,
  Box,
  TextField,
  Button,
} from '@mui/material';
import theme from '@theme/theme';
import AccessAlarmIcon from '@mui/icons-material/AccessAlarm';
import { useTheme } from '@mui/material/styles';

// 🧩 테마 JSON 출력 컴포넌트
const ThemeViewer = () => {
  const theme = useTheme();

  return (
    <Box sx={{ mt: 4 }}>
      <Typography variant="h6">🧠 Current Theme Object</Typography>
      <Paper
        sx={{
          mt: 2,
          p: 2,
          backgroundColor: theme.palette.mode === 'dark' ? '#212121' : '#f5f5f5',
          overflowX: 'auto',
          fontFamily: 'monospace',
          fontSize: '1.2rem',
          maxHeight: 1000,
        }}
      >
        <pre>{JSON.stringify(theme, null, 2)}</pre>
      </Paper>
    </Box>
  );
};

const TemplatePage = () => {
  return (
    <>
      <Container maxWidth="xl" sx={{ my: 4 }}>
        <Typography sx={{ fontSize: '3rem', fontWeight: 600 }}>🎨 MUI Design System Preview</Typography>
        <Typography variant="subtitle1" sx={{ mt: 1, mb: 4 }}>
          This is a dev preview for all styled components using MUI Theme
        </Typography>

        <Divider sx={{ mb: 4 }} />

        {/* Typography */}
        <Typography variant="h4" gutterBottom>
          Typography
        </Typography>
        <Stack spacing={1}>
          <Typography variant="h1">H1 Heading</Typography>
          <Typography variant="h2">H2 Heading</Typography>
          <Typography variant="h3">H3 Heading</Typography>
          <Typography variant="h4">H4 Heading</Typography>
          <Typography variant="h5">H5 Heading</Typography>
          <Typography variant="h6">H6 Heading</Typography>
          <Typography variant="subtitle1">Subtitle 1</Typography>
          <Typography variant="subtitle2">Subtitle 2</Typography>
          <Typography variant="body1">Body 1 - Default text</Typography>
          <Typography variant="body2">Body 2 - Secondary text</Typography>
          <Typography variant="caption">Caption text</Typography>
          <Typography variant="overline">Overline</Typography>
          <Typography variant="button">Button Text</Typography>
        </Stack>

        <Divider sx={{ my: 4 }} />

        {/* Color Palette */}
        <Typography variant="h4" gutterBottom>
          Color Palette
        </Typography>
        <Grid container spacing={2}>
          {Object.entries(theme.palette).map(([key, value]) => {
            if (typeof value === 'object' && value.main) {
              return (
                <Grid item xs={6} md={3} key={key}>
                  <Paper
                    elevation={3}
                    sx={{
                      p: 2,
                      backgroundColor: value.main,
                      color: value.contrastText || '#fff',
                      textAlign: 'center',
                    }}
                  >
                    {key.toUpperCase()}
                    <br />
                    {value.main}
                  </Paper>
                </Grid>
              );
            }
            return null;
          })}
        </Grid>

        <Divider sx={{ my: 4 }} />

        {/* Buttons */}
        <Typography variant="h4" gutterBottom>
          Buttons
        </Typography>
        <Stack spacing={2} direction="row" flexWrap="wrap">
          <Button variant="text">Text</Button>
          <Button variant="contained">Contained</Button>
          <Button variant="outlined">Outlined</Button>
          <Button variant="contained" color="secondary">
            Secondary
          </Button>
          <Button variant="contained" color="success">
            Success
          </Button>
          <Button variant="contained" color="error">
            Error
          </Button>
          <Button variant="contained" startIcon={<AccessAlarmIcon />}>
            With Icon
          </Button>
        </Stack>

        <Divider sx={{ my: 4 }} />

        {/* Chip */}
        <Typography variant="h4" gutterBottom>
          Chips
        </Typography>
        <Stack direction="row" spacing={1}>
          <Chip label="Default" />
          <Chip label="Primary" color="primary" />
          <Chip label="Secondary" color="secondary" />
          <Chip label="Success" color="success" />
          <Chip label="Outlined" variant="outlined" />
          <Chip icon={<AccessAlarmIcon />} label="Icon Chip" />
        </Stack>

        <Divider sx={{ my: 4 }} />

        {/* Spacing & Box */}
        <Typography variant="h4" gutterBottom>
          Spacing & Box
        </Typography>
        <Box sx={{ p: 2, bgcolor: 'grey.100', mb: 1 }}>Padding: 2</Box>
        <Box sx={{ m: 2, bgcolor: 'grey.200', mb: 1 }}>Margin: 2</Box>
        <Box sx={{ px: 4, py: 2, bgcolor: 'grey.300' }}>px: 4, py: 2</Box>

        <Divider sx={{ my: 4 }} />

        {/* Grid */}
        <Typography variant="h4" gutterBottom>
          Grid Layout
        </Typography>
        <Grid container spacing={2}>
          <Grid item xs={12} sm={6} md={3}>
            <Paper sx={{ p: 2 }}>1</Paper>
          </Grid>
          <Grid item xs={12} sm={6} md={3}>
            <Paper sx={{ p: 2 }}>2</Paper>
          </Grid>
          <Grid item xs={12} sm={6} md={3}>
            <Paper sx={{ p: 2 }}>3</Paper>
          </Grid>
          <Grid item xs={12} sm={6} md={3}>
            <Paper sx={{ p: 2 }}>4</Paper>
          </Grid>
        </Grid>

        <Divider sx={{ my: 4 }} />

        {/* Inputs */}
        <Typography variant="h4" gutterBottom>
          Inputs
        </Typography>
        <Stack spacing={2} maxWidth={400}>
          <TextField label="Default" variant="outlined" />
          <TextField label="Filled" variant="filled" />
          <TextField label="Standard" variant="standard" />
        </Stack>

        <Divider sx={{ my: 4 }} />

        {/* Shadows */}
        <Typography variant="h4" gutterBottom>
          Elevation / Shadow
        </Typography>
        <Grid container spacing={2}>
          {[1, 4, 8, 12, 16, 24].map((elev) => (
            <Grid item key={elev}>
              <Paper elevation={elev} sx={{ p: 2 }}>
                elevation={elev}
              </Paper>
            </Grid>
          ))}
        </Grid>

        <ThemeViewer />
      </Container>
    </>
  );
};

export default TemplatePage;
