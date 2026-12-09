package main

import (
	"bytes"
	"encoding/json"
	"strings"
)

var codeKeys = [...]string{"deviceId", "device_id", "deviceid", "id", "sn", "SN"}

func deviceCode(raw string) string {
	raw = strings.TrimSpace(raw)
	if json.Valid([]byte(raw)) {
		decoder := json.NewDecoder(strings.NewReader(raw))
		decoder.UseNumber()
		var fields map[string]any
		if decoder.Decode(&fields) == nil {
			for _, key := range codeKeys {
				var value string
				switch field := fields[key].(type) {
				case string:
					value = strings.TrimSpace(field)
				case json.Number:
					value = field.String()
				case bool:
					if field {
						value = "true"
					} else {
						value = "false"
					}
				}
				if value != "" {
					return value
				}
			}
		}
	}
	if _, query, ok := strings.Cut(raw, "?"); ok {
		for pair := range strings.SplitSeq(query, "&") {
			key, value, found := strings.Cut(pair, "=")
			if !found {
				continue
			}
			for _, allowed := range codeKeys {
				if key == allowed {
					if decoded := strings.TrimSpace(decodeQueryValue(value)); decoded != "" {
						return decoded
					}
				}
			}
		}
	}
	return raw
}

func hexDigit(b byte) int {
	switch {
	case b >= '0' && b <= '9':
		return int(b - '0')
	case b >= 'a' && b <= 'f':
		return int(b - 'a' + 10)
	case b >= 'A' && b <= 'F':
		return int(b - 'A' + 10)
	}
	return -1
}

func decodeQueryValue(value string) string {
	var decoded bytes.Buffer
	for index := 0; index < len(value); index++ {
		b := value[index]
		if b == '%' && index+2 < len(value) {
			high, low := hexDigit(value[index+1]), hexDigit(value[index+2])
			if high >= 0 && low >= 0 {
				decoded.WriteByte(byte(high*16 + low))
				index += 2
				continue
			}
		}
		if b == '+' {
			b = ' '
		}
		decoded.WriteByte(b)
	}
	return strings.ToValidUTF8(decoded.String(), "�")
}
