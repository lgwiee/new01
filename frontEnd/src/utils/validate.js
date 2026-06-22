import { emailReg, phoneReg } from '@/constants/regex'

export function validateEmail(email) {
  return emailReg.test(email)
}

export function validatePhone(phone) {
  return phoneReg.test(phone)
}
