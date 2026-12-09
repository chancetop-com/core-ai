import { createContext, useContext } from 'react';

export interface AsyncKafkaCapabilities {
  enabled: boolean;
  inboundEnabled: boolean;
  outboundEnabled: boolean;
  requestTopic: string;
  resultTopic: string;
}

export interface Capabilities {
  chat: boolean;
  traces: boolean;
  prompts: boolean;
  dashboard: boolean;
  datasetReports: boolean;
  systemPrompts: boolean;
  authRequired: boolean;
  sandboxTerminal: boolean;
  sandboxTerminalGatewayUrl: string;
  asyncKafka: AsyncKafkaCapabilities;
}

export const defaultCapabilities: Capabilities = {
  chat: true,
  traces: true,
  prompts: true,
  dashboard: true,
  datasetReports: false,
  systemPrompts: true,
  authRequired: true,
  sandboxTerminal: false,
  sandboxTerminalGatewayUrl: '',
  asyncKafka: {
    enabled: false,
    inboundEnabled: false,
    outboundEnabled: false,
    requestTopic: '',
    resultTopic: '',
  },
};

export const CapabilitiesContext = createContext<Capabilities>(defaultCapabilities);

export function useCapabilities() {
  return useContext(CapabilitiesContext);
}

export async function fetchCapabilities(): Promise<Capabilities> {
  try {
    const res = await fetch('/api/capabilities');
    if (!res.ok) return defaultCapabilities;
    const caps = await res.json();
    const kafka = caps.async_kafka ?? {};
    return {
      ...defaultCapabilities,
      chat: caps.chat ?? true,
      traces: caps.traces ?? true,
      prompts: caps.prompts ?? true,
      dashboard: caps.dashboard ?? true,
      datasetReports: caps.dataset_reports ?? false,
      systemPrompts: caps.systemPrompts ?? caps.prompts ?? false,
      authRequired: caps.auth_required ?? true,
      sandboxTerminal: caps.sandbox_terminal_enabled ?? false,
      sandboxTerminalGatewayUrl: caps.sandbox_terminal_gateway_url ?? '',
      asyncKafka: {
        enabled: kafka.enabled ?? false,
        inboundEnabled: kafka.inbound_enabled ?? false,
        outboundEnabled: kafka.outbound_enabled ?? false,
        requestTopic: kafka.request_topic ?? '',
        resultTopic: kafka.result_topic ?? '',
      },
    };
  } catch {
    return defaultCapabilities;
  }
}
