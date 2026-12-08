import axios from 'axios';
import type { StoredUserInfo } from './auth';

const base = '/api/user/passkeys';
type Envelope<T> = { code: number; data: T; msg?: string };
export type PasskeyEntry = { id: string; name: string; createdAt: string; lastUsedAt?: string | null };
type Descriptor = Omit<PublicKeyCredentialDescriptor, 'id'> & { id: string };
type CreateOptions = Omit<PublicKeyCredentialCreationOptions, 'challenge' | 'user' | 'excludeCredentials'> & {
  challenge: string; user: Omit<PublicKeyCredentialUserEntity,'id'> & {id:string}; excludeCredentials?: Descriptor[];
};
type LoginOptions = Omit<PublicKeyCredentialRequestOptions,'challenge' | 'allowCredentials'> & {
  challenge: string; allowCredentials?: Descriptor[];
};
type Flow<T> = {flowId:string; publicKey:T};

function result<T>(response: Envelope<T>): T {
  if (response.code !== 200) throw new Error(response.msg || '通行密钥操作失败');
  return response.data;
}

export function supportsPasskeys() {
  return typeof window !== 'undefined' && window.isSecureContext && !!window.PublicKeyCredential && !!navigator.credentials;
}

function buffer(value: string) {
  return Uint8Array.from(atob(value.replace(/-/g,'+').replace(/_/g,'/')), c => c.charCodeAt(0)).buffer;
}

function encode(value: ArrayBuffer) {
  return btoa(Array.from(new Uint8Array(value), b => String.fromCharCode(b)).join(''))
    .replace(/\+/g,'-').replace(/\//g,'_').replace(/=+$/,'');
}

function descriptor(value: Descriptor): PublicKeyCredentialDescriptor {
  return {...value, id:buffer(value.id)};
}

function serialize(value: Credential | null) {
  if (!(value instanceof PublicKeyCredential)) throw new Error('未获得设备授权');
  const response = value.response;
  const common = { id:value.id, rawId:encode(value.rawId), type:value.type, clientExtensionResults:value.getClientExtensionResults() };
  if ('attestationObject' in response) {
    const registration = response as AuthenticatorAttestationResponse;
    return {...common,response:{ clientDataJSON:encode(response.clientDataJSON), attestationObject:encode(registration.attestationObject),
      transports:registration.getTransports?.() || [] }};
  }
  const assertion = response as AuthenticatorAssertionResponse;
  return {...common,response:{clientDataJSON:encode(response.clientDataJSON), authenticatorData:encode(assertion.authenticatorData),
    signature:encode(assertion.signature), userHandle:assertion.userHandle ? encode(assertion.userHandle) : null}};
}

export async function signInWithPasskey() {
  if (!supportsPasskeys()) throw new Error('当前浏览器不支持通行密钥，请使用系统浏览器或其他登录方式');
  const flow = result((await axios.post<Envelope<Flow<LoginOptions>>>(base+'/login/options',{})).data);
  const options = flow.publicKey;
  const credential = await navigator.credentials.get({publicKey:{...options, challenge:buffer(options.challenge),
    allowCredentials:options.allowCredentials?.map(descriptor)}});
  return result((await axios.post<Envelope<StoredUserInfo>>(base+'/login/finish',{flowId:flow.flowId,credential:serialize(credential)})).data);
}

export async function registerPasskey(name: string) {
  if (!supportsPasskeys()) throw new Error('当前浏览器不支持通行密钥，请用系统浏览器打开');
  const flow = result((await axios.post<Envelope<Flow<CreateOptions>>>(base+'/register/options',{})).data);
  const options = flow.publicKey;
  const credential = await navigator.credentials.create({publicKey:{...options,challenge:buffer(options.challenge),
    user:{...options.user,id:buffer(options.user.id)},excludeCredentials:options.excludeCredentials?.map(descriptor)}});
  result((await axios.post<Envelope<unknown>>(base+'/register/finish',{flowId:flow.flowId,name,credential:serialize(credential)})).data);
}

export async function listPasskeys() {
  return result((await axios.get<Envelope<PasskeyEntry[]>>(base)).data);
}
export async function renamePasskey(id:string,name:string) {
  result((await axios.put<Envelope<unknown>>(base+'/'+encodeURIComponent(id),{name})).data);
}
export async function removePasskey(id:string) {
  result((await axios.delete<Envelope<unknown>>(base+'/'+encodeURIComponent(id))).data);
}
export function passkeyError(error:unknown) {
  if (error instanceof DOMException && error.name === 'NotAllowedError') return '未完成设备验证，可重试或选择其他登录方式';
  if (error instanceof DOMException && error.name === 'InvalidStateError') return '这台设备上已绑定此账号的通行密钥';
  if (axios.isAxiosError(error)) return error.response?.data?.msg || '连接失败，请稍后重试';
  return error instanceof Error ? error.message : '通行密钥操作失败';
}
