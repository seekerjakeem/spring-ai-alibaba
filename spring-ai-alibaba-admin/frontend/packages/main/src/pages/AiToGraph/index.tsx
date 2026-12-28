import InnerLayout from '@/components/InnerLayout';
import $i18n from '@/i18n';
import type {
  AiToGraphEnvelope,
  AiToGraphError,
} from '@/services/aiToGraph';
import { generateAiToGraphWorkflow } from '@/services/aiToGraph';
import { createApp } from '@/services/appManage';
import { IAppType } from '@/services/appComponent';
import { getModelSelector } from '@/services/modelService';
import type { IWorkFlowConfig } from '@/types/appManage';
import { Alert, Button, Input, message, Select, Space, Table, Tag } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import dayjs from 'dayjs';
import React, { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import styles from './index.module.less';

const { TextArea } = Input;

/**
 * 服务端 ErrorCode.APP_NAME_EXISTS 的英文文案（runtime 模块 ErrorCode，HTTP 400）。
 *
 * 为什么按文案而不是状态码判定重名：APP_NAME_EXISTS 与 MISSING_PARAMS / INVALID_PARAMS 同为 400，
 * 只看状态码会把"参数错"当成"重名"，白白重试出一个带时间戳名字的垃圾应用。按文案判定的代价是
 * 服务端改了这句文案就失配——失配的后果只是"不再自动重试"，用户仍能看到真实的失败提示，
 * 不会建出错的应用，属于可接受的降级。
 */
const APP_NAME_EXISTS_MESSAGE = 'App name already exists.';

interface IModelOption {
  label: string;
  value: string;
  provider: string;
  modelId: string;
}

interface IInsightRow {
  key: string;
  text: string;
}

/** 服务端错误的可读文本；非 axios 错误退回 error.message。 */
const serverMessage = (error: any): string =>
  error?.response?.data?.message || error?.message || '';

/**
 * 把服务端措辞翻成用户能懂的话（计划 R8）。
 *
 * 后端对"选了没配凭据的供应商"抛的是 `Parameters apikey invalid, api key is invalid.` 这类
 * 带参数名的服务端措辞，原样展示用户不知道该改哪里。这里只映射最常见的三类原因，其余原样透出
 * （后端其它文案本身可读，硬编码一张完整映射表反而会与后端漂移）。
 */
const friendlyGenerationError = (raw: string): string => {
  if (/api ?key is invalid/i.test(raw)) {
    return $i18n.get({
      id: 'main.pages.AiToGraph.index.apiKeyMissing',
      dm: '该供应商未配置 API Key，请在模型服务里补全后重试',
    });
  }
  if (/endpoint is required/i.test(raw)) {
    return $i18n.get({
      id: 'main.pages.AiToGraph.index.endpointMissing',
      dm: '该供应商未配置 Endpoint，请在模型服务里补全后重试',
    });
  }
  if (/model is not enabled/i.test(raw)) {
    return $i18n.get({
      id: 'main.pages.AiToGraph.index.modelNotEnabled',
      dm: '所选模型未在当前工作空间启用，请换一个模型后重试',
    });
  }
  return raw;
};

/**
 * 建应用；同名冲突时加时间戳重试一次。
 *
 * 重试只做一次（计划 §4-5）：第二次仍失败就把服务端的 message 交给用户，不再循环试探。
 * @returns 新应用 id；失败返回 null（错误提示已在这里弹出）
 */
const createWorkflowApp = async (
  name: string,
  config: IWorkFlowConfig,
): Promise<string | null> => {
  try {
    return await createApp({ name, type: IAppType.WORKFLOW, config });
  } catch (error: any) {
    const raw = serverMessage(error);
    if (raw !== APP_NAME_EXISTS_MESSAGE) {
      message.error(
        $i18n.get(
          {
            id: 'main.pages.AiToGraph.index.createFailed',
            dm: '创建应用失败：{message}',
          },
          { message: raw },
        ),
      );
      return null;
    }

    const retryName = `${name}-${dayjs().format('HHmmss')}`;
    try {
      return await createApp({
        name: retryName,
        type: IAppType.WORKFLOW,
        config,
      });
    } catch (retryError: any) {
      message.error(
        $i18n.get(
          {
            id: 'main.pages.AiToGraph.index.createFailed',
            dm: '创建应用失败：{message}',
          },
          { message: serverMessage(retryError) },
        ),
      );
      return null;
    }
  }
};

const AiToGraph: React.FC = () => {
  const navigate = useNavigate();

  const [instruction, setInstruction] = useState('');
  const [modelOptions, setModelOptions] = useState<IModelOption[]>([]);
  const [modelsLoading, setModelsLoading] = useState(false);
  const [selectedModelValue, setSelectedModelValue] = useState<string>();
  const [generating, setGenerating] = useState(false);
  const [errors, setErrors] = useState<AiToGraphError[]>([]);
  const [errorText, setErrorText] = useState('');

  const selectedModel =
    modelOptions.find((item) => item.value === selectedModelValue) || null;

  // 模型下拉自渲染而不是复用 Knowledge/components/ModelSelector：那个组件只吐出
  // `${provider}@@@${model_id}` 一个纯字符串，本页还要把 provider 与 model_id 分别
  // 放进生成请求体，自渲染时把两个字段留在 option 里最省事；value 的拼法与它保持一致，
  // 以后若要合并成同一个组件，选项格式不用再改。
  useEffect(() => {
    let disposed = false;
    setModelsLoading(true);
    getModelSelector('llm')
      .then((res) => {
        if (disposed) return;
        const options: IModelOption[] = [];
        (res.data || []).forEach((group) => {
          (group.models || []).forEach((model) => {
            options.push({
              label: model.name,
              value: `${model.provider}@@@${model.model_id}`,
              provider: model.provider,
              modelId: model.model_id,
            });
          });
        });
        setModelOptions(options);
      })
      .catch(() => {
        // 请求 wrapper 已经弹过带 code / message 的通知，这里不再重复提示，只保证下拉是空的
        if (!disposed) setModelOptions([]);
      })
      .finally(() => {
        if (!disposed) setModelsLoading(false);
      });
    return () => {
      disposed = true;
    };
  }, []);

  const insights: IInsightRow[] = [
    {
      key: 'kb',
      text: $i18n.get({
        id: 'main.pages.AiToGraph.index.inspirationKb',
        dm: '查询知识库，然后以 Markdown 格式输出答案',
      }),
    },
    {
      key: 'translate',
      text: $i18n.get({
        id: 'main.pages.AiToGraph.index.inspirationTranslate',
        dm: '把输入文本翻译成多种语言',
      }),
    },
    {
      key: 'tool',
      text: $i18n.get({
        id: 'main.pages.AiToGraph.index.inspirationTool',
        dm: '根据用户问题先调用工具检索，再总结成一段话',
      }),
    },
  ];

  const insightColumns: ColumnsType<IInsightRow> = [
    {
      title: $i18n.get({
        id: 'main.pages.AiToGraph.index.inspirationIndex',
        dm: '序号',
      }),
      width: 80,
      render: (_value, _record, index) => index + 1,
    },
    {
      title: $i18n.get({
        id: 'main.pages.AiToGraph.index.inspirationSource',
        dm: '灵感来源',
      }),
      dataIndex: 'text',
    },
    {
      title: $i18n.get({
        id: 'main.pages.AiToGraph.index.inspirationAction',
        dm: '操作',
      }),
      width: 120,
      render: (_value, record) => (
        <Button type="link" onClick={() => setInstruction(record.text)}>
          {$i18n.get({
            id: 'main.pages.AiToGraph.index.inspirationUse',
            dm: '使用',
          })}
        </Button>
      ),
    },
  ];

  const handleGenerate = async () => {
    const text = instruction.trim();
    if (!text) {
      message.error(
        $i18n.get({
          id: 'main.pages.AiToGraph.index.instructionRequired',
          dm: '请先输入流程描述',
        }),
      );
      return;
    }
    if (!selectedModel) return;

    setGenerating(true);
    setErrors([]);
    setErrorText('');
    try {
      let envelope: AiToGraphEnvelope;
      try {
        envelope = await generateAiToGraphWorkflow({
          instruction: text,
          provider: selectedModel.provider,
          model_id: selectedModel.modelId,
        });
      } catch (error: any) {
        // 生成请求本身失败（参数被拒 / 超时 / 网络）：同样落到下面的失败区，不建应用。
        // 不用 message.error 是因为 request wrapper 收到非 2xx 时已经弹过一次通知，
        // 再弹一次只会重复；这里补的是"这句服务端措辞到底该怎么改"的人话版本。
        // 输入框内容保持不动，用户改完模型可以直接再点一次。
        const raw = serverMessage(error);
        setErrorText(friendlyGenerationError(raw));
        setErrors([
          {
            code: error?.response?.data?.code || 'REQUEST_FAILED',
            detail: raw,
          },
        ]);
        return;
      }

      if (envelope.errors?.length) {
        setErrors(envelope.errors);
        setErrorText(envelope.error);
        return;
      }

      // 空壳结果不能建应用（计划 §4-6）：判据必须在建应用之前
      if (!envelope.config?.nodes?.length) {
        message.error(
          $i18n.get({
            id: 'main.pages.AiToGraph.index.emptyResult',
            dm: '生成结果为空，未创建应用',
          }),
        );
        return;
      }

      const name =
        envelope.app_name?.trim() ||
        $i18n.get({
          id: 'main.pages.AiToGraph.index.defaultAppName',
          dm: 'AI 生成工作流',
        });
      const appId = await createWorkflowApp(name, envelope.config);
      if (appId) {
        navigate(`/app/workflow/${appId}`);
      }
    } finally {
      setGenerating(false);
    }
  };

  return (
    <InnerLayout
      breadcrumbLinks={[
        {
          title: $i18n.get({
            id: 'main.pages.App.index.home',
            dm: '首页',
          }),
          path: '/',
        },
        {
          title: $i18n.get({
            id: 'main.pages.AiToGraph.index.title',
            dm: 'AI 生成工作流',
          }),
        },
      ]}
    >
      <div className={styles.container}>
        <div className={styles.header}>
          <h2>
            {$i18n.get({
              id: 'main.pages.AiToGraph.index.heading',
              dm: '用一句话生成工作流',
            })}
          </h2>
          <p className={styles.description}>
            {$i18n.get({
              id: 'main.pages.AiToGraph.index.description',
              dm: '描述你要的流程，AI 会生成节点与连线，并直接创建一个可编辑的流程编排应用。',
            })}
          </p>
        </div>

        <div className={styles.section}>
          <h3>
            {$i18n.get({
              id: 'main.pages.AiToGraph.index.instructionLabel',
              dm: '流程描述',
            })}
          </h3>
          <TextArea
            value={instruction}
            onChange={(event) => setInstruction(event.target.value)}
            // 10000 对齐生成器 BoundaryGuard 的指令上限，超过会在生成阶段被拒
            maxLength={10000}
            rows={3}
            showCount
            placeholder={$i18n.get({
              id: 'main.pages.AiToGraph.index.instructionPlaceholder',
              dm: '例如：查询知识库，然后以 Markdown 格式输出答案',
            })}
          />

          <div className={styles.modelField}>
            <span className={styles.fieldLabel}>
              {$i18n.get({
                id: 'main.pages.AiToGraph.index.modelLabel',
                dm: '生成模型',
              })}
            </span>
            <Select
              className={styles.modelSelect}
              value={selectedModelValue}
              onChange={(value) => setSelectedModelValue(value)}
              options={modelOptions}
              loading={modelsLoading}
              showSearch
              optionFilterProp="label"
              placeholder={$i18n.get({
                id: 'main.pages.AiToGraph.index.modelPlaceholder',
                dm: '请选择用于生成的模型',
              })}
            />
          </div>
        </div>

        <div className={styles.actionSection}>
          <Button
            type="primary"
            size="large"
            loading={generating}
            disabled={generating || !selectedModel || !instruction.trim()}
            onClick={handleGenerate}
            className={styles.generateButton}
          >
            {generating
              ? $i18n.get({
                  id: 'main.pages.AiToGraph.index.generating',
                  dm: '生成中...',
                })
              : $i18n.get({
                  id: 'main.pages.AiToGraph.index.generate',
                  dm: '生成工作流',
                })}
          </Button>
          {generating && (
            <div className={styles.hint}>
              {$i18n.get({
                id: 'main.pages.AiToGraph.index.generatingHint',
                dm: '生成通常需要 1–3 分钟，请不要关闭页面',
              })}
            </div>
          )}
        </div>

        {errors.length > 0 && (
          <div className={styles.errorSection}>
            <Alert
              type="error"
              showIcon
              message={$i18n.get({
                id: 'main.pages.AiToGraph.index.errorTitle',
                dm: '生成失败',
              })}
              description={
                <div>
                  {errorText && <p className={styles.errorText}>{errorText}</p>}
                  <Space wrap size={[8, 8]}>
                    {errors.map((item, index) => (
                      <Tag key={`${item.code}-${index}`} color="red">
                        {item.node_id
                          ? `${item.code} · ${item.node_id}`
                          : item.code}
                      </Tag>
                    ))}
                  </Space>
                </div>
              }
            />
          </div>
        )}

        <div className={styles.inspirationSection}>
          <h3>
            {$i18n.get({
              id: 'main.pages.AiToGraph.index.inspirationTitle',
              dm: '灵感来源',
            })}
          </h3>
          <Table<IInsightRow>
            rowKey="key"
            columns={insightColumns}
            dataSource={insights}
            pagination={false}
            size="middle"
          />
        </div>
      </div>
    </InnerLayout>
  );
};

export default AiToGraph;
