const REPO = 'https://github.com/chancetop-com/core-ai';
const LATEST = `${REPO}/releases/latest`;

export const links = {
  repo: REPO,
  releases: `${REPO}/releases`,
  // Desktop builds are pre-releases, so "latest" always resolves to the CLI
  desktop: `${REPO}/releases?q=desktop&expanded=true`,
  cli: LATEST,
  issues: `${REPO}/issues`,
  license: `${REPO}/blob/master/LICENSE`,
  compose: `${REPO}/blob/master/docker-compose.local.yml`
};

const asset = (name: string) => `${LATEST}/download/${name}`;

export const install = [
  {
    id: 'mac',
    label: 'macOS',
    lines: [
      `curl -LO ${asset('core-ai-cli-darwin.tar.gz')}`,
      'tar -xzf core-ai-cli-darwin.tar.gz',
      './core-ai-cli-darwin --version'
    ]
  },
  {
    id: 'linux',
    label: 'Linux',
    lines: [
      `curl -LO ${asset('core-ai-cli-linux.tar.gz')}`,
      'tar -xzf core-ai-cli-linux.tar.gz',
      './core-ai-cli-linux --version'
    ]
  },
  {
    id: 'windows',
    label: 'Windows',
    lines: [
      `Invoke-WebRequest ${asset('core-ai-cli-windows.zip')} -OutFile core-ai-cli.zip`,
      'Expand-Archive core-ai-cli.zip -DestinationPath core-ai-cli',
      '.\\core-ai-cli\\core-ai-cli-windows.exe --version'
    ]
  }
];
