import { useNewYearTheme } from './useNewYearTheme';
import { WALL_PICTURES } from './wall';

/** The wall behind the sign-in card. */
export default function NewYearAuthBackdrop() {
  const { on } = useNewYearTheme();
  if (!on) return null;
  return (
    <div className="new-year-wall new-year-auth-backdrop" style={WALL_PICTURES} aria-hidden="true">
      <span lang="zh-CN">新年快乐</span>
    </div>
  );
}
