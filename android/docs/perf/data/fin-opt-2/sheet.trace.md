trace window: 5377 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      55.9     0.69     1.65
animation                                                79      22.4     0.28     0.83
traversal                                                81      18.5     0.23     0.75
draw-VRI[MainActivity]                                   81      17.9     0.22     0.74
AndroidOwner:measureAndLayout                           110      16.2     0.15     0.41
input                                                    81      14.5     0.18     0.28
VRI[MainActivity]                                        81      14.4     0.18     0.28
Record View#draw()                                       81      13.5     0.17     0.69
AndroidOwner:draw                                        73      10.5     0.14     0.61
AndroidOwner:onTouch                                     96       9.6     0.10     0.38
Compose:recompose                                        33       7.0     0.21     0.28
compose:lazy:prefetch:compose                            19       6.1     0.32     0.41
compose:lazy:prefetch:measure                            19       3.9     0.20     0.41
postAndWait                                              81       3.8     0.05     0.07
compose:lazy:prefetch:apply                              19       3.8     0.20     0.23
Recomposer:recompose                                     14       3.7     0.26     0.31
PausedComposition:applyChanges                           19       3.6     0.19     0.22
TextStringSimpleNode::measure                            17       3.2     0.19     0.39
AndroidOwner:outOfFrameExecutor                          17       1.6     0.09     0.15
TextLayout:initLayout                                    17       1.5     0.09     0.11
Compose:deactivate                                       18       1.4     0.08     0.14
Constructing StaticLayout                                17       1.3     0.08     0.10
Choreographer#scheduleVsyncLocked                        82       1.1     0.01     0.02
Compose:onPositionedCallbacks                            76       0.9     0.01     0.03
Compose:onForgotten                                      18       0.9     0.05     0.12
Compose:applyChanges                                     14       0.6     0.04     0.05
compose:lazy:prefetch:execute:urgent                      1       0.5     0.55     0.55
Compose:recordChanges                                    19       0.5     0.03     0.03
deliverInputEvent src=0x# eventTimeNano=# id=0xdcebe      1       0.5     0.48     0.48
ViewPostImeInputStage id=0xdcebefc0                       1       0.4     0.44     0.44
deliverInputEvent src=0x# eventTimeNano=# id=0xe#         4       0.4     0.11     0.12
ViewPostImeInputStage id=0xe#                             4       0.4     0.10     0.10
deliverInputEvent src=0x# eventTimeNano=# id=0xef#        1       0.4     0.38     0.38
Choreographer#onVsync                                    81       0.3     0.00     0.01
ViewPostImeInputStage id=0xef#                            1       0.3     0.35     0.35
deliverInputEvent src=0x# eventTimeNano=# id=0xd#e#       1       0.3     0.32     0.32
deliverInputEvent src=0x# eventTimeNano=# id=0xe8eb1      1       0.3     0.31     0.31
deliverInputEvent src=0x# eventTimeNano=# id=0xf4f8d      1       0.3     0.31     0.31
deliverInputEvent src=0x# eventTimeNano=# id=0xc0f#       1       0.3     0.30     0.30
ViewPostImeInputStage id=0xd#e#                           1       0.3     0.29     0.29

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     707.2     8.73    10.05
Drawing  0.00  0.00 #.00 #.00                            81     700.5     8.65     9.93
eglSwapBuffersWithDamageKHR                              81     653.1     8.06     9.20
egl::Surface::swapWithDamage                             81     652.5     8.06     9.19
WindowSurfaceVk::swapImpl                                81     652.3     8.05     9.18
WindowSurfaceVk::present                                 81     652.1     8.05     9.18
QueuePresentKHR                                          81     642.4     7.93     9.05
flush commands                                           81      31.3     0.39     0.47
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      19.0     0.12     0.26
~GraphicBuffer                                           81      16.2     0.20     0.39
freeBuffer                                               81      16.1     0.20     0.39
ContextVk::flushAndSubmitCommands                       162      10.0     0.06     0.18
queueBuffer                                             162       9.2     0.06     0.07
Renderer::flushRenderPassCommands                       162       6.6     0.04     0.13
RenderPassCommandBufferHelper::flushToPrimary           162       6.4     0.04     0.12
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       6.1     0.04     0.10
SecondaryCommandBuffer::executeCommands                 243       6.0     0.02     0.12
CircularRRectOp                                        2240       4.7     0.00     0.02
FillRectOp                                              324       4.0     0.01     0.10
DrawAtlasPathOp                                        2054       3.9     0.00     0.02
onFrameAvailable - VRI[MainActivity]#1(f:0,a:1)          81       3.5     0.04     0.06
AtlasTextOp                                             776       2.8     0.00     0.02
Renderer::flushOutsideRPCommands                         81       2.7     0.03     0.09
PathStencilCoverOp                                      162       2.7     0.02     0.04
syncFrameState                                           81       2.3     0.03     0.04
CircleOp                                               1224       2.1     0.00     0.02
prepareTree                                              81       2.0     0.03     0.04
GetPhysicalDeviceSurfaceCapabilitiesKHR                 243       1.4     0.01     0.01
importBuffer                                             81       1.3     0.02     0.03
acquireNextBufferLocked - VRI[MainActivity]#1(f:0,a:     33       1.2     0.04     0.05
GetPhysicalDeviceSurfaceCapabilities2KHR                243       1.2     0.00     0.01
query                                                  1863       1.0     0.00     0.01
Acquire Swap Image Before Swap                           81       1.0     0.01     0.02
AcquireNextImageKHR                                      81       0.9     0.01     0.02
CommandQueue::submitCommands                            162       0.9     0.01     0.02
reportMetricsWithPresentTime                             81       0.8     0.01     0.02
dequeueBuffer - VRI[MainActivity]#1(BLAST Consumer)1     81       0.7     0.01     0.01
FillRRectOp                                             162       0.7     0.00     0.02
egl::Surface::prepareSwap                               162       0.6     0.00     0.01
CommandQueue::queueSubmit                               162       0.6     0.00     0.02
