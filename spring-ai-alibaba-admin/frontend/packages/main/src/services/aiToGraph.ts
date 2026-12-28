import { request } from '@/request';
import type { IWorkFlowConfig } from '@/types/appManage';

export interface AiToGraphError {
  code: string;
  detail: string;
  node_id?: string;
}

export interface AiToGraphEnvelope {
  config: IWorkFlowConfig;
  app_name: string;
  icon: string;
  message: string;
  error: string;
  errors: AiToGraphError[];
}

export interface IAiToGraphGenerateParams {
  instruction: string;
  provider: string;
  model_id: string;
  ideal_output?: string;
}

/**
 * 生成工作流配置。
 *
 * timeout 必须显式给：request wrapper 的默认超时是 60s（见 src/request/request.tsx），
 * 而一次生成最坏 = 单次尝试内的多次模型调用（Planner 最坏 4 次，加上逐节点 Builder 与
 * 瞬态重试），生成器单次请求自身就允许 300s。用默认值会把还在跑的生成判成失败。
 * 900s 是控制者按"只跑 1 次尝试"（见计划 R1）估的上限；生成只跑一次，
 * 所以最坏情况不再随重试次数放大。
 */
export const generateAiToGraphWorkflow = (
  params: IAiToGraphGenerateParams,
): Promise<AiToGraphEnvelope> =>
  request({
    url: '/console/v1/ai-to-graph/generate',
    method: 'POST',
    data: params,
    timeout: 900 * 1000,
  }).then((res) => res.data.data as AiToGraphEnvelope);
