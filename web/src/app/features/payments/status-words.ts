import { TransferStatus } from './wallet';

/** The customer never sees a score or a reason, because that would teach someone how to avoid the checks. */
export const STATUS_WORDS: Record<TransferStatus, string> = {
  PENDING: 'Being processed',
  IN_REVIEW: 'Being checked by a person. The money is reserved',
  COMPLETED: 'Completed',
  REJECTED: 'Not completed. The money is available again',
};

export function isStatus(value: unknown): value is TransferStatus {
  return typeof value === 'string' && Object.hasOwn(STATUS_WORDS, value);
}
