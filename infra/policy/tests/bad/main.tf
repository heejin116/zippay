# 정책 시험용 — 일부러 규칙을 어기는 코드. 적용(apply)하지 않는다. 5개 규칙이 모두 실패해야 정상
resource "cloudstack_firewall" "bad_public_ssh" {
  ip_address_id = "x"
  rule {
    cidr_list = ["0.0.0.0/0"]
    protocol  = "tcp"
    ports     = ["22", "443"] # CKV_ZIPPAY_1: SSH를 인터넷에
  }
}

resource "cloudstack_firewall" "bad_db_range" {
  ip_address_id = "y"
  rule {
    cidr_list = ["10.0.12.0/24"] # CKV_ZIPPAY_2: DB를 대역에
    protocol  = "tcp"
    ports     = ["5432"]
  }
}

resource "cloudstack_egress_firewall" "bad_all" {
  network_id = "z"
  rule {
    cidr_list = ["192.168.10.0/24"]
    protocol  = "all" # CKV_ZIPPAY_3: 아웃바운드 전체 허용
  }
}

resource "cloudstack_instance" "bad_no_key" { # CKV_ZIPPAY_4: 키페어 없음
  name             = "bad"
  service_offering = "Small"
  template         = "t"
  zone             = "DKU"
}

resource "cloudstack_kubernetes_cluster" "bad_no_net" { # CKV_ZIPPAY_5: 네트워크 미지정
  name               = "bad"
  zone               = "DKU"
  kubernetes_version = "v"
  service_offering   = "Medium"
}
