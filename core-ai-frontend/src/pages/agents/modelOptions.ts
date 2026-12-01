import type { GatewayAvailableModel } from '../../api/client';

// Mirrors HubModelService.supportsChat on the server.
export function isChatModel(model?: Pick<GatewayAvailableModel, 'endpointTypes'> | null): boolean {
  if (!model) return false;
  const endpointTypes = model.endpointTypes;
  return !endpointTypes || endpointTypes.length === 0
    || endpointTypes.includes('chat.completions')
    || endpointTypes.includes('responses');
}
