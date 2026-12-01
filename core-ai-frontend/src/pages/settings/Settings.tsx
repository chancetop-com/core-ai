import ApiKeys from './ApiKeys';
import Workspaces from './Workspaces';

export default function Settings() {
  return (
    <div className="h-full overflow-auto">
      <div className="px-6 py-4 border-b" style={{ borderColor: 'var(--color-border)' }}>
        <h1 className="text-lg font-semibold">Settings</h1>
      </div>
      <div className="px-6 pt-6 pb-8 max-w-5xl">
        <ApiKeys />
        <Workspaces />
      </div>
    </div>
  );
}
